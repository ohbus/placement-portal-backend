package com.subhrodip.placementportal.audit.privacy

import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource

internal class PrivacyControllerRouteTest {
    @Test
    fun advertisesEveryTypedPrivacyRoute() {
        val routes = setOf(
            "/privacy/verifications",
            "/privacy/requests/access",
            "/privacy/requests/portability",
            "/privacy/requests/rectification",
            "/privacy/requests/restriction",
            "/privacy/requests/objection",
            "/privacy/requests/erasure-anonymization",
            "/privacy/consents/withdraw",
            "/admin/privacy/requests/{requestId}/approve",
            "/admin/privacy/requests/{requestId}/reject",
            "/admin/privacy/requests/{requestId}/export",
            "/admin/privacy/notices",
            "/admin/privacy/policies",
            "/admin/privacy/retention-policies",
            "/admin/privacy/holds",
            "/admin/privacy/transfers",
            "/admin/privacy/processing-activities",
            "/admin/privacy/dpias",
            "/admin/privacy/breaches",
            "/admin/privacy/data-inventory",
            "/admin/privacy/consent-records",
        )
        val declared = PrivacyController::class.java.declaredMethods
            .flatMap { routePaths(it) }
            .toSet()
        assertTrue(declared.containsAll(routes)) { "missing privacy routes: ${routes - declared}" }
    }

    @Test
    fun routeAdaptersTranslateRuntimeDenialsToProblemResponses() {
        val controller = PrivacyController(
            PrivacyRuntimeService(nullDataSource(), Clock.systemUTC(), "configured-source"),
        )
        val request = PrivacyDtos.RequestCommand(UUID.randomUUID(), UUID.randomUUID())
        val admin = PrivacyDtos.AdminCommand(UUID.randomUUID())
        val governance = PrivacyDtos.GovernanceCommand(UUID.randomUUID(), emptyMap<String, Any>())
        val id = UUID.randomUUID()
        assertUnauthorized(controller.verify(PrivacyDtos.VerificationCommand(UUID.randomUUID(), id), "verify-key", null, null))
        assertUnauthorized(controller.access(request, "access-key", null, null))
        assertUnauthorized(controller.portability(request, "port-key", null, null))
        assertUnauthorized(controller.rectification(request, "rect-key", null, null))
        assertUnauthorized(controller.restriction(request, "restrict-key", null, null))
        assertUnauthorized(controller.objection(request, "object-key", null, null))
        assertUnauthorized(controller.erasure(request, "erase-key", null, null))
        assertUnauthorized(
            controller.withdrawConsent(
                PrivacyDtos.ConsentWithdrawalCommand(UUID.randomUUID(), UUID.randomUUID(), "placement"),
                "withdraw-key",
                null,
                null,
            ),
        )
        assertUnauthorized(controller.status(id, null, null))
        assertUnauthorized(controller.approve(id, admin, "approve-key", "review", null, null))
        assertUnauthorized(controller.reject(id, admin, "reject-key", "review", null, null))
        assertUnauthorized(controller.export(id, PrivacyDtos.ExportCommand(admin.institutionId, "JSON"), "export-key", "review", null, null))
        assertUnauthorized(controller.download(id, UUID.randomUUID(), "capability", null, null))
        assertUnauthorized(controller.notices(governance, "notice-key", "review", null, null))
        assertUnauthorized(controller.policies(governance, "policy-key", "review", null, null))
        assertUnauthorized(controller.retentionPolicies(governance, "retention-key", "review", null, null))
        assertUnauthorized(controller.holds(governance, "hold-key-2", "review", null, null))
        assertUnauthorized(controller.transfers(governance, "transfer-key", "review", null, null))
        assertUnauthorized(controller.processingActivities(governance, "processing-key", "review", null, null))
        assertUnauthorized(controller.dpias(governance, "dpia-key-1", "review", null, null))
        assertUnauthorized(controller.breaches(governance, "breach-key", "review", null, null))
        assertUnauthorized(controller.dataInventory(governance, "inventory-key", "review", null, null))
        assertUnauthorized(controller.consentRecords(governance, "consent-key", "review", null, null))

        // Exercise the caller-supplied correlation path on every adapter.
        val correlationId = UUID.randomUUID()
        assertUnauthorized(controller.verify(PrivacyDtos.VerificationCommand(UUID.randomUUID(), id), "verify-key-2", correlationId, null))
        assertUnauthorized(controller.access(request, "access-key-2", correlationId, null))
        assertUnauthorized(controller.portability(request, "port-key-2", correlationId, null))
        assertUnauthorized(controller.rectification(request, "rect-key-2", correlationId, null))
        assertUnauthorized(controller.restriction(request, "restrict-key-2", correlationId, null))
        assertUnauthorized(controller.objection(request, "object-key-2", correlationId, null))
        assertUnauthorized(controller.erasure(request, "erase-key-2", correlationId, null))
        assertUnauthorized(
            controller.withdrawConsent(
                PrivacyDtos.ConsentWithdrawalCommand(UUID.randomUUID(), UUID.randomUUID(), "placement"),
                "withdraw-key-2",
                correlationId,
                null,
            ),
        )
        assertUnauthorized(controller.status(id, correlationId, null))
        assertUnauthorized(controller.approve(id, admin, "approve-key-2", "review", correlationId, null))
        assertUnauthorized(controller.reject(id, admin, "reject-key-2", "review", correlationId, null))
        assertUnauthorized(controller.export(id, PrivacyDtos.ExportCommand(admin.institutionId, "JSON"), "export-key-2", "review", correlationId, null))
        assertUnauthorized(controller.download(id, UUID.randomUUID(), "capability", correlationId, null))
        assertUnauthorized(controller.notices(governance, "notice-key-2", "review", correlationId, null))
        assertUnauthorized(controller.policies(governance, "policy-key-2", "review", correlationId, null))
        assertUnauthorized(controller.retentionPolicies(governance, "retention-key-2", "review", correlationId, null))
        assertUnauthorized(controller.holds(governance, "hold-key-3", "review", correlationId, null))
        assertUnauthorized(controller.transfers(governance, "transfer-key-2", "review", correlationId, null))
        assertUnauthorized(controller.processingActivities(governance, "processing-key-2", "review", correlationId, null))
        assertUnauthorized(controller.dpias(governance, "dpia-key-2", "review", correlationId, null))
        assertUnauthorized(controller.breaches(governance, "breach-key-2", "review", correlationId, null))
        assertUnauthorized(controller.dataInventory(governance, "inventory-key-2", "review", correlationId, null))
        assertUnauthorized(controller.consentRecords(governance, "consent-key-2", "review", correlationId, null))
    }

    @Test
    fun exportReturnsCreatedForArtifactAndConflictForMissingDuplicateArtifact() {
        val institutionId = UUID.randomUUID()
        val requestId = UUID.randomUUID()
        val artifactId = UUID.randomUUID()
        val admin = Authentication.build(
            "admin",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://issuer.example",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "keycloak",
            ),
        )
        val existingController = PrivacyController(
            PrivacyRuntimeService(exportDataSource(institutionId, requestId, artifactId, includeArtifact = true), Clock.systemUTC(), "keycloak"),
        )
        val existingResponse = existingController.export(
            requestId,
            PrivacyDtos.ExportCommand(institutionId, "JSON"),
            "export-existing-key",
            "review",
            null,
            admin,
        )
        assertEquals(HttpStatus.CREATED, existingResponse.status)
        assertTrue(existingResponse.body() is PrivacyDtos.ArtifactView)

        val missingController = PrivacyController(
            PrivacyRuntimeService(exportDataSource(institutionId, requestId, artifactId, includeArtifact = false), Clock.systemUTC(), "keycloak"),
        )
        val missingResponse = missingController.export(
            requestId,
            PrivacyDtos.ExportCommand(institutionId, "JSON"),
            "export-missing-key",
            "review",
            null,
            admin,
        )
        assertEquals(HttpStatus.CONFLICT, missingResponse.status)

        val concurrentController = PrivacyController(
            PrivacyRuntimeService(
                exportDataSource(institutionId, requestId, artifactId, includeArtifact = false, includeArtifactOnSecondRead = true),
                Clock.systemUTC(),
                "keycloak",
            ),
        )
        val concurrentResponse = concurrentController.export(
            requestId,
            PrivacyDtos.ExportCommand(institutionId, "JSON"),
            "export-concurrent-key",
            "review",
            null,
            admin,
        )
        assertEquals(HttpStatus.CREATED, concurrentResponse.status)
        assertTrue(concurrentResponse.body() is PrivacyDtos.ArtifactView)
    }

    private companion object {
        private fun assertUnauthorized(response: HttpResponse<*>) {
            assertTrue(response.status.code == 401 || response.status.code == 403)
        }

        private fun routePaths(method: Method): Set<String> {
            val paths = mutableSetOf<String>()
            method.getAnnotationsByType(Post::class.java).forEach { paths.add(it.value) }
            method.getAnnotationsByType(Get::class.java).forEach { paths.add(it.value) }
            return paths
        }

        private fun nullDataSource(): DataSource =
            Proxy.newProxyInstance(DataSource::class.java.classLoader, arrayOf(DataSource::class.java)) { _, _, _ -> null } as DataSource

        private fun exportDataSource(
            institutionId: UUID,
            requestId: UUID,
            artifactId: UUID,
            includeArtifact: Boolean,
            includeArtifactOnSecondRead: Boolean = false,
        ): DataSource {
            val intentHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest("$requestId|$institutionId|JSON".toByteArray(StandardCharsets.UTF_8)),
            )
            val now = Timestamp.from(Instant.now().plusSeconds(600))
            val artifactReads = AtomicInteger()
            val connection = Proxy.newProxyInstance(
                Connection::class.java.classLoader,
                arrayOf(Connection::class.java),
            ) { _, method, args ->
                if (method.name != "prepareStatement") return@newProxyInstance null
                val sql = args[0].toString()
                Proxy.newProxyInstance(
                    PreparedStatement::class.java.classLoader,
                    arrayOf(PreparedStatement::class.java),
                ) { _, operation, _ ->
                    if (operation.name != "executeQuery") return@newProxyInstance null
                    val reads = AtomicInteger()
                    val hasRow = when {
                        sql.contains("from privacy_requests") -> true
                        sql.contains("from privacy_artifacts") ->
                            includeArtifact || (includeArtifactOnSecondRead && artifactReads.getAndIncrement() > 0)
                        sql.contains("from privacy_idempotency") -> !includeArtifact
                        else -> false
                    }
                    Proxy.newProxyInstance(
                        ResultSet::class.java.classLoader,
                        arrayOf(ResultSet::class.java),
                    ) { _, getter, cols ->
                        when (getter.name) {
                            "next" -> reads.getAndIncrement() == 0 && hasRow
                            "getObject" -> when (cols[0]) {
                                "request_id" -> requestId
                                "institution_id" -> institutionId
                                "artifact_id", "response_id" -> artifactId
                                else -> null
                            }
                            "getString" -> when (cols[0]) {
                                "status" -> "APPROVED"
                                "type" -> "ACCESS"
                                "format" -> "JSON"
                                "intent_hash" -> intentHash
                                else -> "value"
                            }
                            "getTimestamp" -> if (cols[0] == "completed_at") null else now
                            else -> null
                        }
                    }
                }
            } as Connection
            return Proxy.newProxyInstance(
                DataSource::class.java.classLoader,
                arrayOf(DataSource::class.java),
            ) { _, _, _ -> connection } as DataSource
        }
    }
}
