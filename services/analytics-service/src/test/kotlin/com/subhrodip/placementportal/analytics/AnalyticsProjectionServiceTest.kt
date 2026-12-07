package com.subhrodip.placementportal.analytics

import io.micrometer.core.instrument.Metrics
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class AnalyticsProjectionServiceTest {
    @Test
    fun appliesKnownEventOnceAndQueriesFreshValue() {
        val store = InMemoryStore()
        val service = AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC))
        val event = event("student.enrolled", emptyMap())
        assertEquals("APPLIED", service.accept(event).outcome)
        assertEquals("DUPLICATE", service.accept(event).outcome)
        val snapshot = service.query("enrolment-total", INSTITUTION, institutionScope(INSTITUTION))
        assertEquals(BigDecimal.ONE, snapshot.value)
        assertEquals("FRESH", snapshot.freshness)
    }

    @Test
    fun queryMetricsKeepOnlyBoundedKpiAndFreshnessLabels() {
        val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
        Metrics.addRegistry(registry)
        try {
            val service = AnalyticsProjectionService(InMemoryStore(), Clock.fixed(NOW, ZoneOffset.UTC))
            service.query("enrolment-total", INSTITUTION, institutionScope(INSTITUTION))
            val scrape = registry.scrape()
            assertTrue(scrape.contains("analytics_kpi_queries_total"))
            assertTrue(scrape.contains("kpi=\"enrolment-total\""))
            assertTrue(scrape.contains("freshness=\"NEVER\""))
            assertTrue(
                !scrape.contains("institution_id") && !scrape.contains("actor_id") &&
                    !scrape.contains("correlation_id") && !scrape.contains("email"),
            )
        } finally {
            Metrics.removeRegistry(registry)
        }
    }

    @Test
    fun rejectsUnknownPiiAndInvalidScope() {
        val store = InMemoryStore()
        val service = AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC))
        assertEquals("QUARANTINED", service.accept(event("unknown.event", emptyMap())).outcome)
        assertThrows(AnalyticsException::class.java) {
            service.accept(event("student.enrolled", mapOf("email" to "x")))
        }
        assertThrows(AnalyticsException::class.java) {
            service.query("enrolment-total", INSTITUTION, institutionScope(UUID.randomUUID()))
        }
        assertThrows(AnalyticsException::class.java) {
            service.query("not-a-kpi", INSTITUTION, institutionScope(INSTITUTION))
        }
        assertThrows(AnalyticsException::class.java) {
            service.query("enrolment-total", null, institutionScope(INSTITUTION))
        }
        assertThrows(AnalyticsException::class.java) {
            service.query("enrolment-total", INSTITUTION, null)
        }
    }

    @Test
    fun recordsScopedRejectionsWithoutChangingKpis() {
        val store = InMemoryStore()
        val service = AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC))
        val unknown = event("unknown.event", emptyMap())
        assertEquals("QUARANTINED", service.accept(unknown, institutionScope(INSTITUTION)).outcome)
        assertThrows(AnalyticsException::class.java) {
            service.accept(event("student.enrolled", mapOf("email" to "synthetic")), institutionScope(INSTITUTION))
        }
        assertThrows(AnalyticsException::class.java) {
            service.accept(eventWithInstitution(UUID.randomUUID()), institutionScope(INSTITUTION))
        }
        assertEquals(listOf("INGEST:QUARANTINED", "INGEST:INVALID"), store.operations)
        assertEquals(BigDecimal.ZERO, service.query("enrolment-total", INSTITUTION, institutionScope(INSTITUTION)).value)
    }

    @Test
    fun handlesPaymentAttendanceAndInvalidAmounts() {
        val store = InMemoryStore()
        val service = AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC))
        assertEquals(
            "APPLIED",
            service.accept(event("finance.payment.updated", mapOf("status" to "SUCCEEDED", "amount" to "12.50"))).outcome,
        )
        assertEquals("APPLIED", service.accept(event("attendance.marked", mapOf("shortage" to true))).outcome)
        assertEquals(
            "ACKNOWLEDGED",
            service.accept(event("finance.payment.updated", mapOf("status" to "FAILED", "amount" to "not-money"))).outcome,
        )
        assertEquals("ACKNOWLEDGED", service.accept(event("attendance.marked", mapOf("shortage" to false))).outcome)
    }

    @Test
    fun rebuildsOnlyMatchingInstitutionAndMarksStale() {
        val store = InMemoryStore()
        val service = AnalyticsProjectionService(store, Clock.fixed(NOW.plusSeconds(301), ZoneOffset.UTC))
        val event = event("student.enrolled", emptyMap())
        service.rebuild(INSTITUTION, providerScope("audit"), listOf(event))
        assertEquals("STALE", service.query("enrolment-total", INSTITUTION, providerScope("audit")).freshness)
        assertThrows(AnalyticsException::class.java) {
            service.rebuild(
                INSTITUTION,
                institutionScope(INSTITUTION),
                listOf(event("student.enrolled", emptyMap()), eventWithInstitution(UUID.randomUUID())),
            )
        }
    }

    @Test
    fun globalScopeRequiresRecentMfaAndReason() {
        val denied = AnalyticsScope("issuer", "provider", null, true, "", "source", "", setOf("platform-super-admin"))
        val allowed = providerScope("kpi export")
        assertTrue(!denied.permitsGlobal())
        assertTrue(allowed.permitsGlobal())
        assertTrue(!allowed.permits(null))
        assertTrue(!AnalyticsScope("issuer", "operator", null, false, "MFA_RECENT", "source", "", emptySet()).permits(INSTITUTION))
        assertTrue(
            !AnalyticsScope("issuer", "provider", null, true, "MFA_EXPIRED", "source", "audit", setOf("platform-super-admin"))
                .permits(INSTITUTION),
        )
        assertTrue(
            !AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", "source", " ", setOf("platform-super-admin"))
                .permits(INSTITUTION),
        )
    }

    @Test
    fun projectsEveryCatalogEventAndQuarantinesMalformedAmounts() {
        val store = InMemoryStore()
        val service = AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC))
        assertEquals("APPLIED", service.accept(event("student.application.submitted", emptyMap())).outcome)
        assertEquals("APPLIED", service.accept(event("academics.registration.completed", emptyMap())).outcome)
        assertEquals("APPLIED", service.accept(event("assessment.marks.completed", emptyMap())).outcome)
        assertEquals("APPLIED", service.accept(event("assessment.result.published", emptyMap())).outcome)
        assertEquals("APPLIED", service.accept(event("communication.notice.delivered", emptyMap())).outcome)
        assertEquals("APPLIED", service.accept(event("privacy.request.completed", emptyMap())).outcome)
        assertEquals(
            "QUARANTINED",
            service.accept(event("finance.payment.updated", mapOf("status" to "SUCCEEDED", "amount" to "bad"))).outcome,
        )
        assertEquals(
            "QUARANTINED",
            service.accept(event("finance.payment.updated", mapOf("status" to "SUCCEEDED", "amount" to -1))).outcome,
        )
        assertEquals(
            "ACKNOWLEDGED",
            service.accept(event("finance.payment.updated", mapOf("status" to "FAILED", "amount" to "1"))).outcome,
        )
        assertEquals(
            "QUARANTINED",
            service.accept(event("finance.payment.updated", mapOf("status" to "SUCCEEDED"))).outcome,
        )
        assertEquals(
            "APPLIED",
            service.accept(event("finance.payment.updated", mapOf("status" to "SUCCEEDED", "amount" to 2.5))).outcome,
        )
        assertEquals(
            "QUARANTINED",
            service.accept(event("finance.payment.updated", mapOf("status" to "SUCCEEDED", "amount" to Double.NaN))).outcome,
        )
        assertEquals(
            "QUARANTINED",
            service.accept(event("finance.payment.updated", mapOf("status" to "SUCCEEDED", "amount" to true))).outcome,
        )
    }

    @Test
    fun rejectsMalformedEventsAndNestedPii() {
        val service = AnalyticsProjectionService(InMemoryStore(), Clock.fixed(NOW, ZoneOffset.UTC))
        assertThrows(AnalyticsException::class.java) { service.accept(null) }
        assertThrows(AnalyticsException::class.java) {
            service.accept(ProjectionEvent(null, "student.enrolled", INSTITUTION, NOW, UUID.randomUUID(), emptyMap()))
        }
        assertThrows(AnalyticsException::class.java) {
            service.accept(event("student.enrolled", mapOf("nested" to mapOf("phoneNumber" to "synthetic"))))
        }
        assertThrows(AnalyticsException::class.java) {
            service.accept(event("student.enrolled", mapOf("items" to listOf(mapOf("address" to "synthetic")))))
        }
        val safeNested = hashMapOf<String?, Any?>(null to listOf("synthetic"))
        @Suppress("UNCHECKED_CAST")
        assertEquals("APPLIED", service.accept(event("student.enrolled", safeNested as Map<String, Any>)).outcome)
        assertThrows(AnalyticsException::class.java) {
            service.accept(ProjectionEvent(UUID.randomUUID(), "", INSTITUTION, NOW, UUID.randomUUID(), emptyMap()))
        }
        assertThrows(AnalyticsException::class.java) {
            service.accept(ProjectionEvent(UUID.randomUUID(), "student.enrolled", null, NOW, UUID.randomUUID(), emptyMap()))
        }
        assertThrows(AnalyticsException::class.java) {
            service.accept(ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION, null, UUID.randomUUID(), emptyMap()))
        }
        assertThrows(AnalyticsException::class.java) {
            service.accept(ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION, NOW, null, emptyMap()))
        }
        assertThrows(AnalyticsException::class.java) {
            service.accept(ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION, NOW, UUID.randomUUID(), null))
        }
        assertThrows(AnalyticsException::class.java) {
            service.rebuild(INSTITUTION, institutionScope(INSTITUTION), null)
        }
        assertThrows(AnalyticsException::class.java) { service.rebuild(INSTITUTION, null, emptyList()) }
        assertThrows(AnalyticsException::class.java) { service.rebuild(null, institutionScope(INSTITUTION), emptyList()) }
        assertThrows(AnalyticsException::class.java) {
            service.replay(event("student.enrolled", emptyMap()), institutionScope(INSTITUTION))
        }
        assertThrows(AnalyticsException::class.java) {
            service.replay(event("student.enrolled", emptyMap()), null)
        }
        assertEquals("QUARANTINED", service.replay(event("unknown.event", emptyMap()), providerScope("repair")).outcome)
        val replayed = object : InMemoryStore() {
            override fun claimReplay(event: ProjectionEvent): Boolean = false
        }
        assertEquals(
            "DUPLICATE",
            AnalyticsProjectionService(replayed, Clock.fixed(NOW, ZoneOffset.UTC))
                .replay(event("student.enrolled", emptyMap()), providerScope("repair")).outcome,
        )
    }

    @Test
    fun preservesRetryabilityWhenProjectionEffectFails() {
        val failing = object : InMemoryStore() {
            override fun apply(institutionId: UUID, kpiId: String, delta: BigDecimal, event: ProjectionEvent) {
                throw AnalyticsException("transient")
            }
        }
        val service = AnalyticsProjectionService(failing, Clock.fixed(NOW, ZoneOffset.UTC))
        assertThrows(AnalyticsException::class.java) { service.accept(event("student.enrolled", emptyMap())) }
    }

    @Test
    fun acknowledgesValidNoopsOnceAndRejectsBadRebuildBeforeMutation() {
        val store = InMemoryStore()
        val service = AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC))
        val noop = event("attendance.marked", mapOf("shortage" to false))
        assertEquals("ACKNOWLEDGED", service.accept(noop).outcome)
        assertEquals("DUPLICATE", service.accept(noop).outcome)
        assertEquals(
            "ACKNOWLEDGED",
            service.replay(event("attendance.marked", mapOf("shortage" to false)), providerScope("repair")).outcome,
        )
        assertEquals("ACKNOWLEDGED", service.accept(event("finance.payment.updated", mapOf("status" to "PENDING"))).outcome)
        assertEquals("QUARANTINED", service.accept(event("finance.payment.updated", emptyMap())).outcome)
        val applied = event("student.enrolled", emptyMap())
        service.accept(applied)
        assertThrows(AnalyticsException::class.java) {
            service.rebuild(INSTITUTION, providerScope("repair"), listOf(applied, event("unknown.event", emptyMap())))
        }
        assertEquals(BigDecimal.ONE, service.query("enrolment-total", INSTITUTION, institutionScope(INSTITUTION)).value)
        assertThrows(AnalyticsException::class.java) {
            service.rebuild(INSTITUTION, providerScope("repair"), listOf(applied, applied))
        }
    }

    @Test
    fun auditsReplayAndFailedRebuildWithoutClearingValues() {
        val operations = mutableListOf<String>()
        val store = object : InMemoryStore() {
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
                throw AnalyticsException("transient rebuild failure")
            }
        }
        val service = AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC))
        val enrolled = event("student.enrolled", emptyMap())
        service.accept(enrolled)
        assertThrows(AnalyticsException::class.java) {
            service.rebuild(INSTITUTION, providerScope("repair"), listOf(enrolled))
        }
        assertEquals(BigDecimal.ONE, service.query("enrolment-total", INSTITUTION, institutionScope(INSTITUTION)).value)
        assertEquals("DUPLICATE", service.replay(enrolled, providerScope("repair")).outcome)
        assertEquals(listOf("REBUILD:RUNNING", "REBUILD:FAILED", "REPLAY:STARTED", "REPLAY:DUPLICATE"), operations)
    }

    @Test
    fun auditsEveryReplayOutcomeAndFailsClosedWhenAuditIsUnavailable() {
        val operations = mutableListOf<String>()
        val store = object : InMemoryStore() {
            override fun operation(
                operation: String,
                institutionId: UUID?,
                event: ProjectionEvent?,
                scope: AnalyticsScope,
                outcome: String,
            ) {
                operations.add(outcome)
            }
        }
        val service = AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC))
        assertEquals(
            "ACKNOWLEDGED",
            service.replay(event("attendance.marked", mapOf("shortage" to false)), providerScope("repair")).outcome,
        )
        assertEquals("QUARANTINED", service.replay(event("unknown.event", emptyMap()), providerScope("repair")).outcome)
        assertEquals(listOf("STARTED", "ACKNOWLEDGED", "STARTED", "QUARANTINED"), operations)

        val unavailable = object : InMemoryStore() {
            override fun operation(
                operation: String,
                institutionId: UUID?,
                event: ProjectionEvent?,
                scope: AnalyticsScope,
                outcome: String,
            ) {
                throw AnalyticsException("audit unavailable")
            }
        }
        val blocked = AnalyticsProjectionService(unavailable, Clock.fixed(NOW, ZoneOffset.UTC))
        val enrolled = event("student.enrolled", emptyMap())
        assertThrows(AnalyticsException::class.java) { blocked.replay(enrolled, providerScope("repair")) }
        assertEquals(BigDecimal.ZERO, blocked.query("enrolment-total", INSTITUTION, institutionScope(INSTITUTION)).value)
        assertEquals("APPLIED", blocked.accept(enrolled).outcome)
    }

    @Test
    fun rejectsIncompleteProviderIdentityAndAuthority() {
        val denied = listOf(
            AnalyticsScope(null, INSTITUTION, true, "MFA_RECENT", "repair"),
            AnalyticsScope("issuer", null, null, true, "MFA_RECENT", "source", "repair", setOf("platform-super-admin")),
            AnalyticsScope("issuer", " ", null, true, "MFA_RECENT", "source", "repair", setOf("platform-super-admin")),
            AnalyticsScope(null, "provider", null, true, "MFA_RECENT", "source", "repair", setOf("platform-super-admin")),
            AnalyticsScope(" ", "provider", null, true, "MFA_RECENT", "source", "repair", setOf("platform-super-admin")),
            AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", null, "repair", setOf("platform-super-admin")),
            AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", " ", "repair", setOf("platform-super-admin")),
            AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", "source", "repair", null),
            AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", "source", "repair", setOf("institution-operator")),
            AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", "source", null, setOf("platform-super-admin")),
        )
        for (scope in denied) {
            assertTrue(!scope.permitsGlobal())
            assertTrue(!scope.permits(INSTITUTION))
        }
        assertTrue(
            AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", "source", "repair", setOf("provider-super-admin"))
                .permitsGlobal(),
        )
        assertTrue(!institutionScope(INSTITUTION).permitsGlobal())
    }

    @Test
    fun rejectsNestedListPiiAndHandlesEdgeAmounts() {
        val service = AnalyticsProjectionService(InMemoryStore(), Clock.fixed(NOW, ZoneOffset.UTC))
        assertThrows(AnalyticsException::class.java) {
            service.accept(
                event(
                    "student.enrolled",
                    mapOf("items" to listOf("safe", mapOf("email" to "synthetic@example.test"))),
                ),
            )
        }
        assertEquals(
            "APPLIED",
            service.accept(
                event(
                    "student.enrolled",
                    mapOf("items" to listOf("safe", mapOf("code" to "A"))),
                ),
            ).outcome,
        )
        assertEquals(
            "QUARANTINED",
            service.accept(
                event("finance.payment.updated", mapOf("status" to "SUCCEEDED", "amount" to "not-a-number")),
            ).outcome,
        )
        assertEquals(
            "QUARANTINED",
            service.accept(
                event("finance.payment.updated", mapOf("status" to "SUCCEEDED", "amount" to "0")),
            ).outcome,
        )
        assertEquals(
            "QUARANTINED",
            service.accept(
                event("finance.payment.updated", mapOf("status" to "SUCCEEDED", "amount" to true)),
            ).outcome,
        )
    }

    private open class InMemoryStore : AnalyticsStore {
        private val claimed = mutableListOf<ProjectionEvent>()
        private val values = mutableMapOf<String, KpiSnapshot>()
        private val quarantined = mutableListOf<String>()
        val operations = mutableListOf<String>()

        override fun claim(event: ProjectionEvent): Boolean =
            claimed.none { it.eventId == event.eventId } && claimed.add(event)

        override fun apply(institutionId: UUID, kpiId: String, delta: BigDecimal, event: ProjectionEvent) {
            val key = "$institutionId:$kpiId"
            val old = values[key]
            val next = old?.value?.add(delta) ?: delta
            values[key] = KpiSnapshot(kpiId, institutionId, next, event.occurredAt, "FRESH", event.eventId)
        }

        override fun read(institutionId: UUID, kpiId: String, now: Instant): KpiSnapshot {
            val old = values["$institutionId:$kpiId"]
            return if (old == null) {
                KpiSnapshot(kpiId, institutionId, BigDecimal.ZERO, null, "NEVER", null)
            } else {
                KpiSnapshot(
                    old.kpiId,
                    old.institutionId,
                    old.value,
                    old.lastEventAt,
                    AnalyticsProjectionService.freshness(old.lastEventAt, now),
                    old.lastEventId,
                )
            }
        }

        override fun quarantine(event: ProjectionEvent, reason: String) {
            quarantined.add(reason)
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

        private fun event(type: String, data: Map<String, Any>): ProjectionEvent =
            ProjectionEvent(UUID.randomUUID(), type, INSTITUTION, NOW, UUID.randomUUID(), data)

        private fun institutionScope(institution: UUID): AnalyticsScope =
            AnalyticsScope(
                "synthetic-issuer",
                "operator",
                institution,
                false,
                "MFA_RECENT",
                "synthetic-test-only",
                "routine",
                setOf("institution-operator"),
            )

        private fun providerScope(reason: String): AnalyticsScope =
            AnalyticsScope(
                "synthetic-issuer",
                "provider",
                null,
                true,
                "MFA_RECENT",
                "synthetic-test-only",
                reason,
                setOf("platform-super-admin"),
            )

        private fun eventWithInstitution(institution: UUID): ProjectionEvent =
            ProjectionEvent(UUID.randomUUID(), "student.enrolled", institution, NOW, UUID.randomUUID(), emptyMap())
    }
}
