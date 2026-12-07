package com.subhrodip.placementportal.audit.privacy

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.ApplicationContext
import io.micronaut.runtime.server.EmbeddedServer
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.containers.PostgreSQLContainer
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal class PrivacyHttpRestartIntegrationTest {
    @Test
    fun authenticatedRequestsSurviveHttpServiceRestart() {
        assumeTrue(
            "true".equals(
                System.getProperty("TESTCONTAINERS_ENABLED", System.getenv("TESTCONTAINERS_ENABLED")),
                ignoreCase = true,
            ),
            "set TESTCONTAINERS_ENABLED=true to run Docker-backed HTTP durability coverage",
        )
        PostgreSQLContainer("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).load().migrate()
            val institution = UUID.randomUUID()
            seedPolicy(postgres, institution)
            val consentId = UUID.randomUUID()
            seedConsent(postgres, institution, consentId, "subject-http")
            val challenge = UUID.randomUUID()
            val subjectToken = token("subject-http", institution, challenge, false)
            val correlation = UUID.randomUUID()
            val requestIds = mutableMapOf<String, UUID>()
            val requestId: UUID

            start(postgres).use { server ->
                val client = HttpClient.newHttpClient()
                val verification = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/privacy/verifications",
                    subjectToken,
                    "verification-key",
                    correlation,
                    """{"institutionId":"$institution","challengeId":"$challenge"}""",
                )
                assertEquals(201, verification.statusCode(), verification.body())
                val verificationId = UUID.fromString(JSON.readTree(verification.body()).get("verificationId").asText())
                val requestBody = """{"institutionId":"$institution","verificationId":"$verificationId"}"""
                val created = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/privacy/requests/access",
                    subjectToken,
                    "request-key",
                    correlation,
                    requestBody,
                )
                assertEquals(201, created.statusCode(), created.body())
                requestId = UUID.fromString(JSON.readTree(created.body()).get("requestId").asText())
                requestIds["access"] = requestId
                val duplicate = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/privacy/requests/access",
                    subjectToken,
                    "request-key",
                    correlation,
                    requestBody,
                )
                assertEquals(201, duplicate.statusCode(), duplicate.body())
                assertEquals(requestId, UUID.fromString(JSON.readTree(duplicate.body()).get("requestId").asText()))

                val portabilityBody = """{"institutionId":"$institution","verificationId":"$verificationId"}"""
                val portability = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/privacy/requests/portability",
                    subjectToken,
                    "portability-key",
                    correlation,
                    portabilityBody,
                )
                assertEquals(201, portability.statusCode(), portability.body())
                val portabilityId = UUID.fromString(JSON.readTree(portability.body()).get("requestId").asText())
                requestIds["portability"] = portabilityId
                val portabilityDuplicate = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/privacy/requests/portability",
                    subjectToken,
                    "portability-key",
                    correlation,
                    portabilityBody,
                )
                assertEquals(201, portabilityDuplicate.statusCode(), portabilityDuplicate.body())
                assertEquals(
                    portabilityId,
                    UUID.fromString(JSON.readTree(portabilityDuplicate.body()).get("requestId").asText()),
                )

                val withdrawalBody = """{"institutionId":"$institution","consentId":"$consentId","purpose":"placement"}"""
                val withdrawal = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/privacy/consents/withdraw",
                    subjectToken,
                    "withdraw-key",
                    correlation,
                    withdrawalBody,
                )
                assertEquals(200, withdrawal.statusCode(), withdrawal.body())
                assertEquals("COMPLETED", JSON.readTree(withdrawal.body()).get("status").asText())
                val withdrawalDuplicate = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/privacy/consents/withdraw",
                    subjectToken,
                    "withdraw-key",
                    correlation,
                    withdrawalBody,
                )
                assertEquals(200, withdrawalDuplicate.statusCode(), withdrawalDuplicate.body())
                assertEquals("DUPLICATE", JSON.readTree(withdrawalDuplicate.body()).get("status").asText())

                val requestTemplate = """{"institutionId":"$institution","verificationId":"$verificationId"}"""
                for (operation in listOf("rectification", "restriction", "objection", "erasure-anonymization")) {
                    val operationResponse = send(
                        client,
                        server,
                        "POST",
                        "/api/v1/privacy/requests/$operation",
                        subjectToken,
                        "$operation-key",
                        correlation,
                        requestTemplate,
                    )
                    assertEquals(201, operationResponse.statusCode(), operationResponse.body())
                    requestIds[operation] = UUID.fromString(JSON.readTree(operationResponse.body()).get("requestId").asText())
                }
            }

            start(postgres).use { server ->
                val client = HttpClient.newHttpClient()
                for ((key, id) in requestIds) {
                    val status = send(
                        client,
                        server,
                        "GET",
                        "/api/v1/privacy/requests/$id",
                        subjectToken,
                        null,
                        correlation,
                        null,
                    )
                    assertEquals(200, status.statusCode(), "$key: ${status.body()}")
                    assertEquals(id.toString(), JSON.readTree(status.body()).get("requestId").asText())
                }
                val accessRequestId = requestIds.getValue("access")

                val adminToken = token("admin-http", institution, null, true)
                val missingReason = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/admin/privacy/requests/$accessRequestId/approve",
                    adminToken,
                    "approve-missing-reason",
                    correlation,
                    """{"institutionId":"$institution"}""",
                    null,
                )
                assertEquals(400, missingReason.statusCode(), missingReason.body())

                val rejectedRequestId = requestIds.getValue("rectification")
                val missingMfa = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/admin/privacy/requests/$rejectedRequestId/reject",
                    token("admin-no-mfa", institution, null, false),
                    "reject-missing-mfa",
                    correlation,
                    """{"institutionId":"$institution"}""",
                    "review",
                )
                assertEquals(403, missingMfa.statusCode(), missingMfa.body())
                val rejected = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/admin/privacy/requests/$rejectedRequestId/reject",
                    adminToken,
                    "reject-key",
                    correlation,
                    """{"institutionId":"$institution"}""",
                    "review",
                )
                assertEquals(200, rejected.statusCode(), rejected.body())
                assertEquals("REJECTED", JSON.readTree(rejected.body()).get("status").asText())
                val rejectionDuplicate = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/admin/privacy/requests/$rejectedRequestId/reject",
                    adminToken,
                    "reject-key",
                    correlation,
                    """{"institutionId":"$institution"}""",
                    "review",
                )
                assertEquals(200, rejectionDuplicate.statusCode(), rejectionDuplicate.body())
                assertEquals("REJECTED", JSON.readTree(rejectionDuplicate.body()).get("status").asText())

                val approved = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/admin/privacy/requests/$accessRequestId/approve",
                    adminToken,
                    "approve-key",
                    correlation,
                    """{"institutionId":"$institution"}""",
                    "review",
                )
                assertEquals(200, approved.statusCode(), approved.body())
                assertEquals("APPROVED", JSON.readTree(approved.body()).get("status").asText())

                val exportBody = """{"institutionId":"$institution","format":"JSON"}"""
                val exportUnavailable = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/admin/privacy/requests/$accessRequestId/export",
                    adminToken,
                    "export-restart-key",
                    correlation,
                    exportBody,
                    "review",
                )
                assertEquals(503, exportUnavailable.statusCode(), exportUnavailable.body())
                val exportRetry = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/admin/privacy/requests/$accessRequestId/export",
                    adminToken,
                    "export-restart-key",
                    correlation,
                    exportBody,
                    "review",
                )
                assertEquals(503, exportRetry.statusCode(), exportRetry.body())

                val otherInstitution = UUID.randomUUID()
                val crossInstitutionExport = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/admin/privacy/requests/$accessRequestId/export",
                    token("other-admin-http", otherInstitution, null, true),
                    "other-export-key",
                    correlation,
                    """{"institutionId":"$otherInstitution","format":"JSON"}""",
                    "review",
                )
                assertEquals(404, crossInstitutionExport.statusCode(), crossInstitutionExport.body())

                val crossInstitution = send(
                    client,
                    server,
                    "GET",
                    "/api/v1/privacy/requests/$accessRequestId",
                    token("other-http", otherInstitution, null, false),
                    null,
                    correlation,
                    null,
                )
                assertEquals(404, crossInstitution.statusCode(), crossInstitution.body())

                val governanceRecord = """{"institutionId":"$institution","record":{"value":"synthetic"}}"""
                for (operation in listOf(
                    "notices",
                    "retention-policies",
                    "transfers",
                    "processing-activities",
                    "dpias",
                    "breaches",
                    "data-inventory",
                    "consent-records",
                )) {
                    val path = "/api/v1/admin/privacy/$operation"
                    val governanceMissingReason = send(
                        client,
                        server,
                        "POST",
                        path,
                        adminToken,
                        "$operation-missing-reason",
                        correlation,
                        governanceRecord,
                        null,
                    )
                    assertEquals(400, governanceMissingReason.statusCode(), governanceMissingReason.body())
                    val createdGovernance = send(
                        client,
                        server,
                        "POST",
                        path,
                        adminToken,
                        "$operation-key",
                        correlation,
                        governanceRecord,
                        "review",
                    )
                    assertEquals(201, createdGovernance.statusCode(), createdGovernance.body())
                    val duplicateGovernance = send(
                        client,
                        server,
                        "POST",
                        path,
                        adminToken,
                        "$operation-key",
                        correlation,
                        governanceRecord,
                        "review",
                    )
                    assertEquals(201, duplicateGovernance.statusCode(), duplicateGovernance.body())
                    assertEquals("DUPLICATE", JSON.readTree(duplicateGovernance.body()).get("status").asText())
                }

                val holdRecord =
                    """{"institutionId":"$institution","record":{"institutionId":"$institution","subjectRef":"subject-http","reason":"legal hold"}}"""
                val hold = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/admin/privacy/holds",
                    adminToken,
                    "holds-key",
                    correlation,
                    holdRecord,
                    "review",
                )
                assertEquals(201, hold.statusCode(), hold.body())

                val policyRecord =
                    """{"institutionId":"$institution","record":{"policyId":"governance-policy","purpose":"privacy","noticeVersion":"v1","retentionClass":"short","legalBases":["consent"],"consentRequired":false,"active":true}}"""
                val policy = send(
                    client,
                    server,
                    "POST",
                    "/api/v1/admin/privacy/policies",
                    adminToken,
                    "policies-key",
                    correlation,
                    policyRecord,
                    "review",
                )
                assertEquals(201, policy.statusCode(), policy.body())
            }

            dataSource(postgres).connection.use { connection ->
                connection.prepareStatement("select count(*) from privacy_audit where correlation_id = ?").use { statement ->
                    statement.setObject(1, correlation)
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertNotEquals(0, result.getInt(1))
                    }
                }
            }
            dataSource(postgres).connection.use { connection ->
                connection.prepareStatement("select count(*) from privacy_artifacts where request_id = ?").use { statement ->
                    statement.setObject(1, requestId)
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals(0, result.getInt(1), "failed export must not leave a durable artifact row")
                    }
                }
            }
            dataSource(postgres).connection.use { connection ->
                connection.prepareStatement(
                    "select count(*) from privacy_idempotency where operation = ? and idempotency_key = ?",
                ).use { statement ->
                    statement.setString(1, "privacy.request.export")
                    statement.setString(2, "export-restart-key")
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals(0, result.getInt(1), "failed export must not claim its idempotency key")
                    }
                }
            }
        }
    }

    private companion object {
        private val JSON = ObjectMapper()
        private const val ISSUER = "https://issuer.example"
        private const val AUDIENCE = "audit-service"
        private const val SECRET = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

        private fun start(postgres: PostgreSQLContainer<*>): EmbeddedServer =
            ApplicationContext.run(
                EmbeddedServer::class.java,
                mapOf(
                    "micronaut.server.port" to -1,
                    "DB_URL" to postgres.jdbcUrl,
                    "DB_USERNAME" to postgres.username,
                    "DB_PASSWORD" to postgres.password,
                    "datasources.default.url" to postgres.jdbcUrl,
                    "datasources.default.username" to postgres.username,
                    "datasources.default.password" to postgres.password,
                    "micronaut.security.token.jwt.claims-validators.issuer" to ISSUER,
                    "micronaut.security.token.jwt.claims-validators.audience" to AUDIENCE,
                    "micronaut.security.token.jwt.signatures.secret.test.secret" to SECRET,
                    "micronaut.security.token.jwt.signatures.secret.test.jws-algorithm" to "HS256",
                    "micronaut.security.token.jwt.signatures.jwks.keycloak.url" to "http://127.0.0.1:65535/disabled",
                    "placementportal.security.mfa-assurance-source" to "keycloak",
                    "placementportal.privacy.artifact-endpoint" to "http://127.0.0.1:65535",
                ),
            )

        private fun send(
            client: HttpClient,
            server: EmbeddedServer,
            method: String,
            path: String,
            token: String,
            idempotencyKey: String?,
            correlationId: UUID,
            body: String?,
            reason: String? = "review",
        ): HttpResponse<String> {
            val request = HttpRequest.newBuilder(server.uri.resolve(path))
                .header("Authorization", "Bearer $token")
                .header("X-Correlation-Id", correlationId.toString())
            if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey)
            if (reason != null && path.startsWith("/api/v1/admin/")) request.header("X-Access-Reason", reason)
            if (body != null) request.header("Content-Type", "application/json")
            if ("GET" == method) request.GET()
            else request.method(method, HttpRequest.BodyPublishers.ofString(body ?: ""))
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString())
        }

        private fun token(subject: String, institution: UUID?, challenge: UUID?, admin: Boolean): String {
            val header = mapOf("alg" to "HS256", "typ" to "JWT")
            val claims = mutableMapOf<String, Any>(
                "iss" to ISSUER,
                "aud" to AUDIENCE,
                "sub" to subject,
                "iat" to Instant.now().epochSecond,
                "nbf" to Instant.now().minusSeconds(1).epochSecond,
                "exp" to Instant.now().plusSeconds(600).epochSecond,
                "mfa_assurance_source" to "keycloak",
            )
            if (institution != null) claims["institution_id"] = institution.toString()
            if (challenge != null) {
                claims["privacy_subject_verified"] = "true"
                claims["privacy_challenge_id"] = challenge.toString()
                claims["privacy_verification_expires_at"] = Instant.now().plusSeconds(3600).toString()
            }
            if (admin) {
                claims["mfa_assurance"] = "MFA_RECENT"
                claims["roles"] = listOf("platform-super-admin")
            }
            val encodedHeader = encode(JSON.writeValueAsBytes(header))
            val encodedClaims = encode(JSON.writeValueAsBytes(claims))
            val signingInput = "$encodedHeader.$encodedClaims"
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(SECRET.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
            return "$signingInput.${encode(mac.doFinal(signingInput.toByteArray(StandardCharsets.UTF_8)))}"
        }

        private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        private fun dataSource(postgres: PostgreSQLContainer<*>): PGSimpleDataSource =
            PGSimpleDataSource().apply {
                setUrl(postgres.jdbcUrl)
                user = postgres.username
                password = postgres.password
            }

        private fun seedPolicy(postgres: PostgreSQLContainer<*>, institution: UUID) {
            dataSource(postgres).connection.use { connection ->
                connection.prepareStatement(
                    """
                    insert into privacy_policies(policy_id, institution_id, purpose, legal_basis, notice_version,
                      retention_class, consent_required, active, recorded_at)
                    values ('default', ?, 'privacy', 'legal-obligation', 'v1', 'short', false, true, now())
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, institution)
                    statement.executeUpdate()
                }
            }
        }

        private fun seedConsent(postgres: PostgreSQLContainer<*>, institution: UUID, consentId: UUID, subject: String) {
            dataSource(postgres).connection.use { connection ->
                connection.prepareStatement(
                    """
                    insert into privacy_consents(consent_id, institution_id, subject_ref, purpose, status, effective_at)
                    values (?, ?, ?, 'placement', 'GRANTED', now())
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, consentId)
                    statement.setObject(2, institution)
                    statement.setString(3, subject)
                    statement.executeUpdate()
                }
            }
        }
    }
}
