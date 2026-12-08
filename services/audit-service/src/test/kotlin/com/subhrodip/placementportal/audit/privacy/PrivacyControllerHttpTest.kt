package com.subhrodip.placementportal.audit.privacy

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.ApplicationContext
import io.micronaut.runtime.server.EmbeddedServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.sql.DataSource

internal class PrivacyControllerHttpTest {
    @Test
    fun policiesAndGovernanceEndpointsDeserializeCommandsSerializeOutcomesAndEnforceFailClosedErrors() {
        val institutionId = UUID.randomUUID()
        val correlationId = UUID.randomUUID()
        val adminToken = token("admin-http-test", institutionId)

        startServer().use { server ->
            val client = HttpClient.newHttpClient()

            val policyBody =
                """{"institutionId":"$institutionId","record":{"policyId":"retention-v1","purpose":"placement","noticeVersion":"v1","retentionClass":"standard","legalBases":["consent"],"consentRequired":true,"active":true}}"""
            val createdPolicy = send(
                client,
                server,
                "/api/v1/admin/privacy/policies",
                adminToken,
                "policy-http-key-1",
                correlationId,
                policyBody,
            )
            assertEquals(201, createdPolicy.statusCode(), createdPolicy.body())
            val policyOutcome = JSON.readTree(createdPolicy.body())
            assertEquals(institutionId.toString(), policyOutcome.get("institutionId").asText())
            assertEquals("COMPLETED", policyOutcome.get("status").asText())
            assertEquals(correlationId.toString(), policyOutcome.get("correlationId").asText())
            assertNotNull(UUID.fromString(policyOutcome.get("operationId").asText()))
            assertNotNull(Instant.parse(policyOutcome.get("recordedAt").asText()))

            val genericRecordBody = """{"institutionId":"$institutionId","record":{"policyKey":"retention","days":365}}"""
            val createdRetention = send(
                client,
                server,
                "/api/v1/admin/privacy/retention-policies",
                adminToken,
                "retention-http-key-1",
                correlationId,
                genericRecordBody,
            )
            assertEquals(201, createdRetention.statusCode(), createdRetention.body())
            val retentionOutcome = JSON.readTree(createdRetention.body())
            assertEquals(institutionId.toString(), retentionOutcome.get("institutionId").asText())
            assertEquals("COMPLETED", retentionOutcome.get("status").asText())

            val incompletePolicy = send(
                client,
                server,
                "/api/v1/admin/privacy/policies",
                adminToken,
                "policy-http-key-2",
                correlationId,
                genericRecordBody,
            )
            assertEquals(422, incompletePolicy.statusCode(), incompletePolicy.body())
            assertTrue(
                incompletePolicy.headers().firstValue("Content-Type").orElse("").contains("application/problem+json"),
                incompletePolicy.headers().map().toString(),
            )

            val missingIdempotency = send(
                client,
                server,
                "/api/v1/admin/privacy/policies",
                adminToken,
                null,
                correlationId,
                policyBody,
            )
            assertEquals(422, missingIdempotency.statusCode(), missingIdempotency.body())
            assertTrue(
                missingIdempotency.headers().firstValue("Content-Type").orElse("").contains("application/problem+json"),
                missingIdempotency.headers().map().toString(),
            )
            assertEquals(422, JSON.readTree(missingIdempotency.body()).get("status").asInt())

            val invalidAuth = send(
                client,
                server,
                "/api/v1/admin/privacy/policies",
                "invalid.jwt.token",
                "policy-http-key-3",
                correlationId,
                policyBody,
            )
            assertEquals(401, invalidAuth.statusCode(), invalidAuth.body())
        }
    }

    private companion object {
        private val JSON = ObjectMapper()
        private const val ISSUER = "https://issuer.example"
        private const val AUDIENCE = "audit-service"
        private const val SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

        private fun startServer(): EmbeddedServer {
            val context = ApplicationContext.builder(
                mapOf(
                    "micronaut.server.port" to -1,
                    "datasources.default.enabled" to false,
                    "flyway.datasources.default.enabled" to false,
                    "micronaut.security.token.jwt.claims-validators.issuer" to ISSUER,
                    "micronaut.security.token.jwt.claims-validators.audience" to AUDIENCE,
                    "micronaut.security.token.jwt.signatures.secret.test.secret" to SECRET,
                    "micronaut.security.token.jwt.signatures.secret.test.jws-algorithm" to "HS256",
                    "micronaut.security.token.jwt.signatures.jwks.keycloak.url" to "http://127.0.0.1:65535/disabled",
                    "placementportal.security.mfa-assurance-source" to "keycloak",
                    "placementportal.privacy.artifact-endpoint" to "http://127.0.0.1:65535",
                ),
            ).build()
            context.registerSingleton(DataSource::class.java, stubDataSource())
            context.start()
            return context.getBean(EmbeddedServer::class.java).start()
        }

        private fun send(
            client: HttpClient,
            server: EmbeddedServer,
            path: String,
            token: String,
            idempotencyKey: String?,
            correlationId: UUID,
            body: String,
        ): HttpResponse<String> {
            val request = HttpRequest.newBuilder(server.uri.resolve(path))
                .header("Authorization", "Bearer $token")
                .header("X-Correlation-Id", correlationId.toString())
                .header("X-Access-Reason", "policy-governance-test")
                .header("Content-Type", "application/json")
            if (idempotencyKey != null) {
                request.header("Idempotency-Key", idempotencyKey)
            }
            request.POST(HttpRequest.BodyPublishers.ofString(body))
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString())
        }

        private fun token(subject: String, institution: UUID): String {
            val header = mapOf("alg" to "HS256", "typ" to "JWT")
            val now = Instant.now()
            val claims = mapOf(
                "iss" to ISSUER,
                "aud" to AUDIENCE,
                "sub" to subject,
                "iat" to now.epochSecond,
                "nbf" to now.minusSeconds(1).epochSecond,
                "exp" to now.plusSeconds(600).epochSecond,
                "institution_id" to institution.toString(),
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "keycloak",
                "roles" to listOf("platform-super-admin"),
            )
            val encodedHeader = encode(JSON.writeValueAsBytes(header))
            val encodedClaims = encode(JSON.writeValueAsBytes(claims))
            val signingInput = "$encodedHeader.$encodedClaims"
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(SECRET.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
            return "$signingInput.${encode(mac.doFinal(signingInput.toByteArray(StandardCharsets.UTF_8)))}"
        }

        private fun encode(bytes: ByteArray): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        private fun stubDataSource(): DataSource {
            val emptyResultSet = Proxy.newProxyInstance(
                ResultSet::class.java.classLoader,
                arrayOf(ResultSet::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "next" -> false
                    else -> null
                }
            } as ResultSet
            val statement = Proxy.newProxyInstance(
                PreparedStatement::class.java.classLoader,
                arrayOf(PreparedStatement::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "executeQuery" -> emptyResultSet
                    "executeUpdate" -> 1
                    else -> null
                }
            } as PreparedStatement
            val connection = Proxy.newProxyInstance(
                Connection::class.java.classLoader,
                arrayOf(Connection::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "prepareStatement" -> statement
                    else -> null
                }
            } as Connection
            return Proxy.newProxyInstance(
                DataSource::class.java.classLoader,
                arrayOf(DataSource::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "getConnection" -> connection
                    else -> null
                }
            } as DataSource
        }
    }
}
