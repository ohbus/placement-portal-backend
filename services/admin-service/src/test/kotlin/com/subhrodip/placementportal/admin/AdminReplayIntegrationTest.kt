package com.subhrodip.placementportal.admin

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.ApplicationContext
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.token.jwt.generator.JwtTokenGenerator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.sql.DriverManager
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

internal class AdminReplayIntegrationTest {
    @Test
    fun replayAcknowledgementsSurviveConcurrencyRestartAndDependencyFailure() {
        PostgreSQLContainer("postgres:16-alpine").use { postgres ->
            HttpClient.newHttpClient().use { client ->
                postgres.start()
                val record = UUID.randomUUID()
                val global = command(record, null)
                val provider: String
                val original: JsonNode
                start(postgres, true).use { first ->
                    start(postgres, false).use { replica ->
                        provider = token(first, "operator", null, "MFA_RECENT")
                        val left = client.sendAsync(
                            request(first, provider, global, UUID.randomUUID()),
                            HttpResponse.BodyHandlers.ofString(),
                        )
                        val right = client.sendAsync(
                            request(replica, provider, global, UUID.randomUUID()),
                            HttpResponse.BodyHandlers.ofString(),
                        )
                        val firstResult = body(left.get(10, TimeUnit.SECONDS), 202)
                        val secondResult = body(right.get(10, TimeUnit.SECONDS), 202)
                        assertEquals(
                            setOf("ACCEPTED", "DUPLICATE"),
                            setOf(firstResult.get("status").asText(), secondResult.get("status").asText()),
                        )
                        assertSameAcknowledgement(firstResult, secondResult)
                        original = firstResult
                    }
                }

                start(postgres, false).use { restarted ->
                    val retry = body(
                        client.send(request(restarted, provider, global, null), HttpResponse.BodyHandlers.ofString()),
                        202,
                    )
                    assertEquals("DUPLICATE", retry.get("status").asText())
                    assertSameAcknowledgement(original, retry)

                    val conflict = body(
                        client.send(
                            request(restarted, provider, command(UUID.randomUUID(), null), null),
                            HttpResponse.BodyHandlers.ofString(),
                        ),
                        409,
                    )
                    assertEquals("IDEMPOTENCY_CONFLICT", conflict.get("errorName").asText())
                    assertFalse(conflict.has("commandId"))
                    val otherProvider = token(restarted, "another-operator", null, "MFA_RECENT")
                    assertEquals(
                        409,
                        client.send(request(restarted, otherProvider, global, null), HttpResponse.BodyHandlers.ofString())
                            .statusCode(),
                    )

                    val staleProvider = token(restarted, "operator", null, "MFA_STALE")
                    assertEquals(
                        403,
                        client.send(request(restarted, staleProvider, global, null), HttpResponse.BodyHandlers.ofString())
                            .statusCode(),
                    )
                    val institution = UUID.randomUUID()
                    val otherInstitution = UUID.randomUUID()
                    val operator = token(restarted, "operator", institution, "MFA_RECENT")
                    val scoped = body(
                        client.send(
                            request(restarted, operator, command(record, institution), null),
                            HttpResponse.BodyHandlers.ofString(),
                        ),
                        202,
                    )
                    assertEquals("ACCEPTED", scoped.get("status").asText())
                    assertNotEquals(original.get("commandId"), scoped.get("commandId"))
                    assertEquals(
                        403,
                        client.send(
                            request(restarted, operator, command(record, otherInstitution), null),
                            HttpResponse.BodyHandlers.ofString(),
                        ).statusCode(),
                    )
                    val otherOperator = token(restarted, "operator", otherInstitution, "MFA_RECENT")
                    val otherScoped = body(
                        client.send(
                            request(restarted, otherOperator, command(record, otherInstitution), null),
                            HttpResponse.BodyHandlers.ofString(),
                        ),
                        202,
                    )
                    assertEquals("ACCEPTED", otherScoped.get("status").asText())
                    assertNotEquals(scoped.get("commandId"), otherScoped.get("commandId"))

                    DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
                        connection.createStatement().use { statement ->
                            statement.executeQuery("select count(*) from replay_commands").use { rows ->
                                assertTrue(rows.next())
                                assertEquals(3L, rows.getLong(1))
                            }
                            statement.executeQuery(
                                "select reason, traceparent from replay_commands " +
                                    "where idempotency_key='$KEY' and institution_id is null",
                            ).use { rows ->
                                assertTrue(rows.next())
                                assertEquals("synthetic replay review", rows.getString("reason"))
                                assertEquals(TRACEPARENT, rows.getString("traceparent"))
                            }
                            statement.execute(
                                "create function suppress_replay() returns trigger language plpgsql" +
                                    " as $$ begin return null; end; $$",
                            )
                            statement.execute(
                                "create trigger suppress_replay before insert on replay_commands" +
                                    " for each row execute function suppress_replay()",
                            )
                            val unusedInstitution = UUID.randomUUID()
                            val unusedOperator = token(restarted, "operator", unusedInstitution, "MFA_RECENT")
                            assertEquals(
                                503,
                                client.send(
                                    request(restarted, unusedOperator, command(record, unusedInstitution), null),
                                    HttpResponse.BodyHandlers.ofString(),
                                ).statusCode(),
                            )
                        }
                    }

                    postgres.stop()
                    val correlation = UUID.randomUUID()
                    val unavailable = client.send(
                        request(restarted, provider, global, correlation),
                        HttpResponse.BodyHandlers.ofString(),
                    )
                    assertEquals(
                        "application/problem+json",
                        unavailable.headers().firstValue("Content-Type").orElseThrow(),
                    )
                    assertEquals(
                        correlation.toString(),
                        unavailable.headers().firstValue("X-Correlation-Id").orElseThrow(),
                    )
                    val problem = body(unavailable, 503)
                    assertEquals("DEPENDENCY_UNAVAILABLE", problem.get("errorName").asText())
                    assertFalse(problem.has("commandId"))
                }
            }
        }
    }

    private companion object {
        private val JSON = ObjectMapper()
        private const val ISSUER = "https://synthetic.example.test"
        private const val MFA_SOURCE = "authenticator-backed"
        private const val KEY = "synthetic-replay-key"
        private const val TRACEPARENT = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01"

        private fun start(postgres: PostgreSQLContainer<*>, migrate: Boolean): EmbeddedServer =
            ApplicationContext.run(
                EmbeddedServer::class.java,
                mapOf(
                    "micronaut.server.port" to -1,
                    "datasources.default.url" to postgres.jdbcUrl,
                    "datasources.default.username" to postgres.username,
                    "datasources.default.password" to postgres.password,
                    "flyway.datasources.default.enabled" to migrate,
                    "micronaut.security.token.jwt.claims-validators.issuer" to ISSUER,
                    "micronaut.security.token.jwt.claims-validators.audience" to "admin-service",
                    "micronaut.security.token.jwt.signatures.secret.generator.secret" to
                        "synthetic-admin-signing-key-with-at-least-thirty-two-bytes",
                    "micronaut.security.token.jwt.signatures.jwks.keycloak.url" to "http://127.0.0.1:65535/disabled",
                    "placementportal.security.mfa-assurance-source" to MFA_SOURCE,
                    "placementportal.telemetry.otlp-endpoint" to "http://localhost:4317",
                ),
            )

        private fun token(server: EmbeddedServer, subject: String, institution: UUID?, assurance: String): String {
            val role = if (institution == null) "platform-super-admin" else "institution-operator"
            val claims = mutableMapOf<String, Any>(
                "iss" to ISSUER,
                "sub" to subject,
                "aud" to "admin-service",
                "exp" to Instant.now().plusSeconds(120).epochSecond,
                "roles" to listOf(role),
                "mfa_assurance" to assurance,
                "mfa_assurance_source" to MFA_SOURCE,
            )
            if (institution != null) {
                claims["institution_id"] = institution.toString()
            }
            return server.applicationContext.getBean(JwtTokenGenerator::class.java).generateToken(claims).orElseThrow()
        }

        private fun command(record: UUID, institution: UUID?): Map<String, String> =
            if (institution == null) {
                mapOf("scope" to "GLOBAL_PROVIDER", "dlqRecordId" to record.toString())
            } else {
                mapOf(
                    "scope" to "INSTITUTION",
                    "dlqRecordId" to record.toString(),
                    "institutionId" to institution.toString(),
                )
            }

        private fun request(
            server: EmbeddedServer,
            token: String,
            command: Map<String, String>,
            correlation: UUID?,
        ): HttpRequest {
            val request = HttpRequest.newBuilder(server.uri.resolve("/api/v1/admin/reliability/replay"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer $token")
                .header("X-Access-Reason", "synthetic replay review")
                .header("traceparent", TRACEPARENT)
                .header("Idempotency-Key", KEY)
            if (correlation != null) {
                request.header("X-Correlation-Id", correlation.toString())
            }
            return request.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(command))).build()
        }

        private fun body(response: HttpResponse<String>, status: Int): JsonNode {
            assertEquals(status, response.statusCode(), response.body())
            return JSON.readTree(response.body())
        }

        private fun assertSameAcknowledgement(first: JsonNode, retry: JsonNode) {
            assertEquals(first.get("commandId"), retry.get("commandId"))
            assertEquals(first.get("correlationId"), retry.get("correlationId"))
        }
    }
}
