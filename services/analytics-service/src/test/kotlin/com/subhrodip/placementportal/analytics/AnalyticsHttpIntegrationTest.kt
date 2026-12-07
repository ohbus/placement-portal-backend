package com.subhrodip.placementportal.analytics

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.micrometer.core.instrument.Metrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.token.jwt.generator.JwtTokenGenerator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.UUID

internal class AnalyticsHttpIntegrationTest {
    @Test
    fun explicitIngressPreservesScopedLifecycleProjectionsAcrossRestart() {
        val lifecycle = mapOf(
            "student.application.submitted" to "application-conversion",
            "student.enrolled" to "enrolment-total",
            "academics.registration.completed" to "registration-completion",
            "attendance.marked" to "attendance-shortage",
            "finance.payment.updated" to "fees-demanded-collected-outstanding",
            "assessment.marks.completed" to "marks-completion",
            "assessment.result.published" to "results-published",
        )
        val enrolledId = UUID.randomUUID()
        val enrolled = event(enrolledId, "student.enrolled", Instant.now(), emptyMap())
        PostgreSQLContainer("postgres:16-alpine").use { postgres ->
            HttpClient.newHttpClient().use { client ->
                val registry = SimpleMeterRegistry()
                postgres.start()
                Metrics.addRegistry(registry)
                try {
                    start(postgres, true).use { server ->
                        val token = token(server, INSTITUTION, SOURCE)
                        assertEquals(401, send(client, server, "POST", "/events", enrolled, null).statusCode())
                        for ((key, kpiId) in lifecycle) {
                            val data: Map<String, Any> = when (key) {
                                "attendance.marked" -> mapOf("shortage" to true)
                                "finance.payment.updated" -> mapOf("status" to "SUCCEEDED", "amount" to "12.50")
                                else -> emptyMap()
                            }
                            val payload = if (key == "student.enrolled") {
                                enrolled
                            } else {
                                event(UUID.randomUUID(), key, Instant.now(), data)
                            }
                            assertEquals(
                                "APPLIED",
                                body(send(client, server, "POST", "/events", payload, token)).path("outcome").asText(),
                            )
                            val snapshot = body(send(client, server, "GET", "/kpis/$kpiId/$INSTITUTION", null, token))
                            assertEquals("FRESH", snapshot.path("freshness").asText())
                            assertEquals(
                                if (key == "finance.payment.updated") 12.5 else 1.0,
                                snapshot.path("value").asDouble(),
                            )
                        }
                        assertTrue(
                            send(client, server, "POST", "/events", enrolled, token(server, OTHER, SOURCE)).statusCode() >= 400,
                        )
                        assertTrue(
                            send(client, server, "POST", "/events", enrolled, token(server, INSTITUTION, "untrusted"))
                                .statusCode() >= 400,
                        )
                        assertTrue(
                            send(
                                client,
                                server,
                                "GET",
                                "/kpis/enrolment-total/$INSTITUTION",
                                null,
                                token(server, OTHER, SOURCE),
                            ).statusCode() >= 400,
                        )
                        val old = event(
                            UUID.randomUUID(),
                            "communication.notice.delivered",
                            Instant.now().minusSeconds(600),
                            emptyMap(),
                        )
                        assertEquals(
                            "APPLIED",
                            body(send(client, server, "POST", "/events", old, token)).path("outcome").asText(),
                        )
                        assertEquals(
                            "STALE",
                            body(send(client, server, "GET", "/kpis/notices-delivered/$INSTITUTION", null, token))
                                .path("freshness").asText(),
                        )
                        val unknownWithoutReason = event(UUID.randomUUID(), "unknown.event", Instant.now(), emptyMap())
                        assertEquals(
                            "QUARANTINED",
                            body(send(client, server, "POST", "/events", unknownWithoutReason, token, null))
                                .path("outcome").asText(),
                        )
                        val invalidWithoutReason = event(
                            UUID.randomUUID(),
                            "student.enrolled",
                            Instant.now(),
                            mapOf("email" to "synthetic@example.test"),
                        )
                        assertTrue(
                            send(client, server, "POST", "/events", invalidWithoutReason, token, null).statusCode() >= 400,
                        )
                        val counter = registry.find("analytics.kpi.queries")
                            .tags("kpi", "notices-delivered", "freshness", "STALE").counter()
                        assertTrue(counter != null && counter.count() >= 1)
                        assertEquals(
                            setOf("kpi", "freshness"),
                            counter!!.id.tags.map { it.key }.toSet(),
                        )
                    }
                    start(postgres, false).use { restarted ->
                        val token = token(restarted, INSTITUTION, SOURCE)
                        assertEquals(
                            "DUPLICATE",
                            body(send(client, restarted, "POST", "/events", enrolled, token)).path("outcome").asText(),
                        )
                        assertEquals(
                            1,
                            body(send(client, restarted, "GET", "/kpis/enrolment-total/$INSTITUTION", null, token))
                                .path("value").asInt(),
                        )
                    }
                } finally {
                    Metrics.removeRegistry(registry)
                    registry.close()
                }
            }
        }
    }

    private companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101")
        private val OTHER = UUID.fromString("00000000-0000-0000-0000-000000000102")
        private const val ISSUER = "https://synthetic.example.test"
        private const val SOURCE = "synthetic-test-only"
        private val JSON = ObjectMapper()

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
                    "micronaut.security.token.jwt.claims-validators.audience" to "analytics-service",
                    "micronaut.security.token.jwt.signatures.secret.generator.secret" to
                        "synthetic-analytics-signing-key-with-at-least-thirty-two-bytes",
                    "micronaut.security.token.jwt.signatures.jwks.keycloak.url" to "http://127.0.0.1:65535/disabled",
                    "placementportal.security.mfa-assurance-source" to SOURCE,
                    "placementportal.telemetry.otlp-endpoint" to "http://127.0.0.1:4317",
                ),
            )

        private fun token(server: EmbeddedServer, institution: UUID, source: String): String =
            server.applicationContext.getBean(JwtTokenGenerator::class.java).generateToken(
                mapOf(
                    "iss" to ISSUER,
                    "sub" to "synthetic-operator",
                    "aud" to "analytics-service",
                    "exp" to Instant.now().plusSeconds(120).epochSecond,
                    "roles" to listOf("institution-operator"),
                    "institution_id" to institution.toString(),
                    "mfa_assurance" to "MFA_RECENT",
                    "mfa_assurance_source" to source,
                ),
            ).orElseThrow()

        private fun event(id: UUID, type: String, time: Instant, data: Map<String, Any>): String =
            JSON.writeValueAsString(
                mapOf(
                    "eventId" to id,
                    "type" to type,
                    "institutionId" to INSTITUTION,
                    "occurredAt" to time.toString(),
                    "correlationId" to UUID.randomUUID(),
                    "data" to data,
                ),
            )

        private fun send(
            client: HttpClient,
            server: EmbeddedServer,
            method: String,
            path: String,
            payload: String?,
            token: String?,
            reason: String? = "synthetic explicit ingress",
        ): HttpResponse<String> {
            val request = HttpRequest.newBuilder(server.uri.resolve("/api/v1/analytics$path"))
                .timeout(Duration.ofSeconds(15))
            if (token != null) request.header("Authorization", "Bearer $token")
            if (payload != null) request.header("Content-Type", "application/json")
            if (reason != null) request.header("X-Access-Reason", reason)
            return client.send(
                request.method(
                    method,
                    if (payload == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(payload),
                ).build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        }

        private fun body(response: HttpResponse<String>): JsonNode {
            assertTrue(response.statusCode() in 200..299, response.body())
            return JSON.readTree(response.body())
        }
    }
}
