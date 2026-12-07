package com.subhrodip.placementportal.analytics

import io.micronaut.http.HttpResponse
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class AnalyticsControllerTest {
    @Test
    fun enforcesInstitutionScopeForIngestAndReads() {
        val store = TestStore()
        val controller = AnalyticsController(
            AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC)),
            "synthetic-issuer",
            "erp-api",
            "synthetic-test-only",
        )
        val authentication = Authentication.build(
            "operator",
            listOf("institution-operator"),
            mapOf(
                "aud" to "erp-api",
                "iss" to "synthetic-issuer",
                "institution_id" to INSTITUTION.toString(),
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "synthetic-test-only",
            ),
        )
        val event = ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION, NOW, UUID.randomUUID(), emptyMap())
        val response: HttpResponse<AnalyticsProjectionService.ProjectionResult> = controller.ingest(event, authentication, null)
        assertEquals("APPLIED", response.body()?.outcome)
        assertEquals(1, controller.query("enrolment-total", INSTITUTION, authentication, null).value.toInt())
        assertThrows(AnalyticsException::class.java) {
            controller.ingest(
                ProjectionEvent(UUID.randomUUID(), "student.enrolled", UUID.randomUUID(), NOW, UUID.randomUUID(), emptyMap()),
                authentication,
                null,
            )
        }
    }

    @Test
    fun providerControlsRebuildAndReplayNeedMfaAndReason() {
        val store = TestStore()
        val controller = AnalyticsController(
            AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC)),
            "synthetic-issuer",
            "erp-api",
            "synthetic-test-only",
        )
        val provider = Authentication.build(
            "provider",
            listOf("platform-super-admin"),
            mapOf(
                "aud" to "erp-api",
                "iss" to "synthetic-issuer",
                "global_provider" to true,
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "synthetic-test-only",
            ),
        )
        val event = ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION, NOW, UUID.randomUUID(), emptyMap())
        assertThrows(AnalyticsException::class.java) {
            controller.rebuild(AnalyticsController.RebuildCommand(INSTITUTION, listOf(event)), provider, null)
        }
        assertEquals(
            "REBUILT",
            controller.rebuild(AnalyticsController.RebuildCommand(INSTITUTION, listOf(event)), provider, "incident-42")
                .body()?.get("status"),
        )
        assertEquals("APPLIED", controller.replay(eventWithNewId(), provider, "incident-42").body()?.outcome)
        assertEquals(listOf("REBUILD:RUNNING", "REBUILD:SUCCEEDED", "REPLAY:STARTED", "REPLAY:APPLIED"), store.operations)
        assertEquals(2, controller.query("enrolment-total", INSTITUTION, provider, "incident-42").value.toInt())
    }

    @Test
    fun rejectsMissingOrMalformedAuthentication() {
        val store = TestStore()
        val controller = AnalyticsController(
            AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC)),
            "synthetic-issuer",
            "erp-api",
            "synthetic-test-only",
        )
        val event = ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION, NOW, UUID.randomUUID(), emptyMap())
        assertThrows(AnalyticsException::class.java) { controller.ingest(event, null, null) }
        val malformed = Authentication.build("operator", mapOf("institution_id" to "bad"))
        assertThrows(AnalyticsException::class.java) { controller.ingest(event, malformed, null) }
        val noScope = Authentication.build("operator", emptyMap())
        assertThrows(AnalyticsException::class.java) { controller.ingest(event, noScope, null) }
        val blankSubject = Authentication.build("", mapOf("institution_id" to INSTITUTION.toString()))
        assertThrows(AnalyticsException::class.java) { controller.ingest(event, blankSubject, null) }
    }

    @Test
    fun acceptsUuidClaimAndDeniesGlobalQueryWithoutMfaReason() {
        val store = TestStore()
        val controller = AnalyticsController(
            AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC)),
            "synthetic-issuer",
            "erp-api",
            "synthetic-test-only",
        )
        val authentication = Authentication.build(
            "operator",
            listOf("institution-operator"),
            mapOf(
                "aud" to "erp-api",
                "iss" to "synthetic-issuer",
                "institution_id" to INSTITUTION,
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "synthetic-test-only",
            ),
        )
        val event = ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION, NOW, UUID.randomUUID(), emptyMap())
        assertEquals("APPLIED", controller.ingest(event, authentication, "routine").body()?.outcome)
        val provider = Authentication.build(
            "provider",
            listOf("platform-super-admin"),
            mapOf(
                "aud" to "erp-api",
                "iss" to "synthetic-issuer",
                "global_provider" to true,
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "synthetic-test-only",
            ),
        )
        assertThrows(AnalyticsException::class.java) {
            controller.query("enrolment-total", INSTITUTION, provider, null)
        }
    }

    @Test
    fun rejectsUntrustedClaimsAndBooleanProviderEscalation() {
        val controller = AnalyticsController(
            AnalyticsProjectionService(TestStore(), Clock.fixed(NOW, ZoneOffset.UTC)),
            "synthetic-issuer",
            "erp-api",
            "synthetic-test-only",
        )
        val valid = mapOf<String, Any>(
            "iss" to "synthetic-issuer",
            "aud" to listOf("erp-api"),
            "institution_id" to INSTITUTION,
            "mfa_assurance" to "MFA_RECENT",
            "mfa_assurance_source" to "synthetic-test-only",
        )
        for (claim in listOf("iss", "aud", "mfa_assurance", "mfa_assurance_source")) {
            val invalid = HashMap(valid)
            invalid[claim] = "untrusted"
            val authentication = Authentication.build("operator", listOf("institution-operator"), invalid)
            assertThrows(AnalyticsException::class.java) { controller.ingest(eventWithNewId(), authentication, null) }
            invalid.remove(claim)
            val missing = Authentication.build("operator", listOf("institution-operator"), invalid)
            assertThrows(AnalyticsException::class.java) { controller.ingest(eventWithNewId(), missing, null) }
        }
        val booleanProvider = HashMap(valid)
        booleanProvider["global_provider"] = true
        val operator = Authentication.build("operator", listOf("institution-operator"), booleanProvider)
        assertThrows(AnalyticsException::class.java) { controller.replay(eventWithNewId(), operator, "incident") }
        val provider = Authentication.build("provider", listOf("provider-super-admin"), valid)
        assertEquals("APPLIED", controller.replay(eventWithNewId(), provider, "incident").body()?.outcome)
        val unconfigured = AnalyticsController(
            AnalyticsProjectionService(TestStore(), Clock.fixed(NOW, ZoneOffset.UTC)),
            "",
            "",
            "",
        )
        assertThrows(AnalyticsException::class.java) { unconfigured.ingest(eventWithNewId(), provider, "incident") }
    }

    private class TestStore : AnalyticsStore {
        private val claimed = mutableListOf<ProjectionEvent>()
        private val values = mutableMapOf<String, KpiSnapshot>()
        val operations = mutableListOf<String>()

        override fun claim(event: ProjectionEvent): Boolean =
            claimed.none { it.eventId == event.eventId } && claimed.add(event)

        override fun apply(institutionId: UUID, kpiId: String, delta: BigDecimal, event: ProjectionEvent) {
            val key = "$institutionId:$kpiId"
            val old = values[key]
            val value = old?.value?.add(delta) ?: delta
            values[key] = KpiSnapshot(kpiId, institutionId, value, event.occurredAt, "FRESH", event.eventId)
        }

        override fun read(institutionId: UUID, kpiId: String, now: Instant): KpiSnapshot =
            values["$institutionId:$kpiId"]
                ?: KpiSnapshot(kpiId, institutionId, BigDecimal.ZERO, null, "NEVER", null)

        override fun quarantine(event: ProjectionEvent, reason: String) {
        }

        override fun acknowledge(event: ProjectionEvent) {
        }

        override fun operation(
            operation: String,
            institutionId: UUID?,
            event: ProjectionEvent?,
            scope: AnalyticsScope,
            outcome: String,
        ) {
            operations.add("$operation:$outcome")
        }

        override fun rebuild(institutionId: UUID, effects: List<AnalyticsStore.ProjectionEffect>) {
            clear(institutionId)
            for (effect in effects) {
                claim(effect.event)
                if (effect.kpiId != null) {
                    apply(institutionId, effect.kpiId, effect.value!!, effect.event)
                }
            }
        }

        private fun clear(institutionId: UUID) {
            values.keys.removeIf { it.startsWith("$institutionId:") }
            claimed.removeIf { institutionId == it.institutionId }
        }
    }

    private companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101")
        private val NOW = Instant.parse("2026-01-01T00:00:00Z")

        private fun eventWithNewId(): ProjectionEvent =
            ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION, NOW, UUID.randomUUID(), emptyMap())
    }
}
