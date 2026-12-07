package com.subhrodip.placementportal.audit

import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Get
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

internal class AuditAccessControllerRouteTest {
    @Test
    fun declaresBoundedAuditSearchRoute() {
        val method = AuditAccessController::class.java.getDeclaredMethod(
            "search",
            String::class.java,
            String::class.java,
            UUID::class.java,
            String::class.java,
            Instant::class.java,
            Instant::class.java,
            Integer::class.java,
            String::class.java,
            Authentication::class.java,
        )
        assertEquals("/events", method.getAnnotation(Get::class.java).value)
        val export = AuditAccessController::class.java.getDeclaredMethod(
            "export",
            String::class.java,
            String::class.java,
            UUID::class.java,
            String::class.java,
            Instant::class.java,
            Instant::class.java,
            Integer::class.java,
            String::class.java,
            String::class.java,
            Authentication::class.java,
        )
        assertEquals("/events/export", export.getAnnotation(Get::class.java).value)
        val admin = AuditAccessController::class.java.getDeclaredMethod(
            "adminSearch",
            String::class.java,
            UUID::class.java,
            String::class.java,
            String::class.java,
            UUID::class.java,
            String::class.java,
            Instant::class.java,
            Instant::class.java,
            Integer::class.java,
            UUID::class.java,
            String::class.java,
            String::class.java,
            Authentication::class.java,
        )
        assertEquals("/admin/events", admin.getAnnotation(Get::class.java).value)
    }

    @Test
    fun adminSearchEnforcesProviderScopeAndReturnsEvents() {
        val institution = UUID.randomUUID()
        val provider = Authentication.build(
            "provider",
            listOf("platform-super-admin"),
            mapOf("mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "keycloak"),
        )
        val operator = Authentication.build(
            "operator",
            listOf("institution-operator"),
            mapOf(
                "institution_id" to institution.toString(),
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "keycloak",
            ),
        )
        val event = AuditIngestionService.AuditEvent(
            UUID.randomUUID(),
            "actor-hash",
            institution,
            "registration",
            UUID.randomUUID(),
            "SUCCESS",
            Instant.now(),
            UUID.randomUUID(),
            null,
            "standard",
        )
        val controller = AuditAccessController(StubAuditService(listOf(event), null), "keycloak")
        assertEquals(
            HttpStatus.OK,
            controller.adminSearch("GLOBAL_PROVIDER", null, null, null, null, null, null, null, 50, null, null, "provider review", provider).status,
        )
        assertEquals(
            HttpStatus.OK,
            controller.adminSearch("INSTITUTION", institution, null, null, null, null, null, null, 50, null, null, "institution review", operator).status,
        )
        assertEquals(
            HttpStatus.FORBIDDEN,
            controller.adminSearch("GLOBAL_PROVIDER", null, null, null, null, null, null, null, 50, null, null, "provider review", operator).status,
        )
        assertEquals(
            HttpStatus.FORBIDDEN,
            controller.adminSearch("INSTITUTION", UUID.randomUUID(), null, null, null, null, null, null, 50, null, null, "institution review", operator).status,
        )
        assertEquals(
            HttpStatus.FORBIDDEN,
            controller.adminSearch("INSTITUTION", institution, null, null, null, null, null, null, 50, null, null, "", operator).status,
        )
        assertEquals(
            HttpStatus.BAD_REQUEST,
            controller.adminSearch("GLOBAL_PROVIDER", null, null, null, null, null, null, null, 101, null, null, "provider review", provider).status,
        )
        assertEquals(
            HttpStatus.OK,
            controller.adminSearchFiltered(
                "GLOBAL_PROVIDER",
                null,
                "registration",
                "actor-hash",
                event.targetId,
                "SUCCESS",
                null,
                null,
                1,
                event.correlationId,
                AuditIngestionService.cursor(event),
                "provider review",
                provider,
            ).status,
        )
        assertEquals(
            HttpStatus.BAD_REQUEST,
            controller.adminSearchFiltered("GLOBAL_PROVIDER", null, null, null, null, null, null, null, 1, null, "invalid", "provider review", provider).status,
        )
    }

    @Test
    fun deniesMissingScopeRoleOrReasonBeforeStorageAccess() {
        val controller = AuditAccessController(StubAuditService(emptyList(), null))
        val institution = UUID.randomUUID()
        val authentication = Authentication.build(
            "operator",
            listOf("audit-reader"),
            mapOf("institution_id" to institution.toString()),
        )

        assertEquals(HttpStatus.FORBIDDEN, controller.search(null, null, null, null, null, null, 50, null, authentication).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.search(null, null, null, null, null, null, 50, "review", null).status)
        assertEquals(
            HttpStatus.FORBIDDEN,
            controller.search(
                null,
                null,
                null,
                null,
                null,
                null,
                50,
                "review",
                Authentication.build("student", emptyList(), mapOf("institution_id" to institution.toString())),
            ).status,
        )
        assertEquals(HttpStatus.BAD_REQUEST, controller.search(null, null, null, null, null, null, 101, "review", authentication).status)
        assertTrue(controller.search(null, null, null, null, null, null, 0, "review", authentication).status == HttpStatus.BAD_REQUEST)
    }

    @Test
    fun mapsSuccessfulSearchAndStorageFailures() {
        val institution = UUID.randomUUID()
        val authentication = Authentication.build(
            "operator",
            listOf("audit-reader"),
            mapOf("institution_id" to institution.toString()),
        )
        val event = AuditIngestionService.AuditEvent(
            UUID.randomUUID(),
            "actor-hash",
            institution,
            "registration",
            UUID.randomUUID(),
            "SUCCESS",
            Instant.now(),
            UUID.randomUUID(),
            null,
            "standard",
        )

        assertEquals(
            HttpStatus.OK,
            AuditAccessController(StubAuditService(listOf(event), null))
                .search("registration", null, null, null, null, null, 50, "review", authentication).status,
        )
        assertEquals(
            HttpStatus.BAD_REQUEST,
            AuditAccessController(StubAuditService(null, IllegalArgumentException()))
                .search(null, null, null, null, null, null, 50, "review", authentication).status,
        )
        assertEquals(
            HttpStatus.SERVICE_UNAVAILABLE,
            AuditAccessController(StubAuditService(null, AuditIngestionService.AuditIngestionException("storage unavailable")))
                .search(null, null, null, null, null, null, 50, "review", authentication).status,
        )
    }

    @Test
    fun exportsSanitizedCsvWithBoundedFormatAndScope() {
        val institution = UUID.randomUUID()
        val authentication = Authentication.build(
            "operator",
            listOf("audit-reader"),
            mapOf("institution_id" to institution.toString()),
        )
        val event = AuditIngestionService.AuditEvent(
            UUID.randomUUID(),
            "actor-hash",
            institution,
            "registration,review",
            UUID.randomUUID(),
            "SUCCESS",
            Instant.now(),
            UUID.randomUUID(),
            null,
            "standard",
        )
        val controller = AuditAccessController(StubAuditService(listOf(event), null), "keycloak")

        val response: HttpResponse<*> = controller.export("registration", null, null, null, null, null, 10, "csv", "review", authentication)
        assertEquals(HttpStatus.OK, response.status)
        assertEquals(MediaType.TEXT_CSV_TYPE, response.contentType.orElseThrow())
        assertTrue(response.body().toString().contains("registration,review"))
        assertEquals(HttpStatus.BAD_REQUEST, controller.export(null, null, null, null, null, null, 10, "json", "review", authentication).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.export(null, null, null, null, null, null, 10, "csv", "review", null).status)
    }

    private class StubAuditService(
        private val events: List<AuditEvent>?,
        private val failure: RuntimeException?,
    ) : AuditIngestionService(nullDataSource()) {
        override fun search(institutionId: UUID?, action: String?, limit: Int): List<AuditEvent> {
            if (failure != null) throw failure
            return events.orEmpty().toList()
        }

        override fun searchGlobal(
            actorHash: String?,
            targetId: UUID?,
            action: String?,
            outcome: String?,
            from: Instant?,
            to: Instant?,
            correlationId: UUID?,
            cursor: String?,
            limit: Int,
        ): List<AuditEvent> {
            if (failure != null) throw failure
            if ("invalid" == cursor) throw IllegalArgumentException("invalid cursor")
            return events.orEmpty().toList()
        }

        override fun search(
            institutionId: UUID?,
            actorHash: String?,
            targetId: UUID?,
            action: String?,
            outcome: String?,
            from: Instant?,
            to: Instant?,
            limit: Int,
        ): List<AuditEvent> = search(institutionId, action, limit)

        override fun searchGlobal(
            actorHash: String?,
            targetId: UUID?,
            action: String?,
            outcome: String?,
            from: Instant?,
            to: Instant?,
            limit: Int,
        ): List<AuditEvent> = search(null, action, limit)
    }

    private companion object {
        private fun nullDataSource(): DataSource =
            Proxy.newProxyInstance(
                DataSource::class.java.classLoader,
                arrayOf(DataSource::class.java),
            ) { _, _, _ -> null } as DataSource
    }
}
