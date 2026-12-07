package com.subhrodip.placementportal.analytics

import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

interface AnalyticsStore {
    fun accept(
        event: ProjectionEvent,
        kpiId: String?,
        delta: BigDecimal?,
        noop: Boolean,
        scope: AnalyticsScope?,
    ): String {
        if (!claim(event)) return "DUPLICATE"
        if (delta == null && noop) {
            acknowledge(event)
            return "ACKNOWLEDGED"
        }
        if (delta == null) {
            quarantineAndAudit(event, "UNKNOWN_EVENT_TYPE", scope)
            return "QUARANTINED"
        }
        apply(event.institutionId!!, kpiId!!, delta, event)
        return "APPLIED"
    }

    fun claim(event: ProjectionEvent): Boolean

    fun claimReplay(event: ProjectionEvent): Boolean = claim(event)

    fun apply(institutionId: UUID, kpiId: String, delta: BigDecimal, event: ProjectionEvent)

    fun applyAndAudit(
        institutionId: UUID,
        kpiId: String,
        delta: BigDecimal,
        event: ProjectionEvent,
        scope: AnalyticsScope,
    ) {
        apply(institutionId, kpiId, delta, event)
        operation("REPLAY", institutionId, event, scope, "APPLIED")
    }

    fun read(institutionId: UUID, kpiId: String, now: Instant): KpiSnapshot

    fun quarantine(event: ProjectionEvent, reason: String)

    fun quarantineAndAudit(
        event: ProjectionEvent,
        reason: String,
        scope: AnalyticsScope?,
        operation: String = "INGEST",
    ) {
        quarantine(event, reason)
        if (scope != null) operation(operation, event.institutionId, event, scope, "QUARANTINED")
    }

    fun acknowledge(event: ProjectionEvent): Unit = throw AnalyticsException("event acknowledgement unavailable")

    fun acknowledgeAndAudit(event: ProjectionEvent, scope: AnalyticsScope) {
        acknowledge(event)
        operation("REPLAY", event.institutionId, event, scope, "ACKNOWLEDGED")
    }

    fun rebuild(institutionId: UUID, effects: List<ProjectionEffect>): Unit =
        throw AnalyticsException("atomic rebuild unavailable")

    fun operation(operation: String, institutionId: UUID?, event: ProjectionEvent?, scope: AnalyticsScope, outcome: String): Unit =
        throw AnalyticsException("operation audit unavailable")

    data class ProjectionEffect(val event: ProjectionEvent, val kpiId: String?, val value: BigDecimal?)
}
