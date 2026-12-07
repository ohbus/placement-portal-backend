package com.subhrodip.placementportal.analytics

import io.micrometer.core.instrument.Metrics
import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID

@Singleton
class AnalyticsProjectionService internal constructor(
    private val store: AnalyticsStore,
    private val clock: Clock,
) {
    @Inject
    constructor(store: AnalyticsStore) : this(store, Clock.systemUTC())

    fun accept(event: ProjectionEvent?): ProjectionResult = accept(event, null)

    /**
     * Consumes an event after the caller's institution scope has been checked.
     * The no-scope overload is retained for trusted in-process consumers only.
     */
    fun accept(event: ProjectionEvent?, scope: AnalyticsScope?): ProjectionResult {
        if (scope != null && !scope.permits(event?.institutionId)) {
            Metrics.counter("analytics.events", "outcome", "SCOPE_DENIED").increment()
            throw AnalyticsException("event institution scope denied")
        }
        try {
            validateEvent(event)
        } catch (exception: AnalyticsException) {
            Metrics.counter("analytics.events", "outcome", "INVALID").increment()
            auditRejected(event, scope, "INVALID")
            throw exception
        }
        val validEvent = requireNotNull(event)
        val delta = delta(validEvent)
        val noop = delta == null && isNoop(validEvent)
        val outcome = store.accept(validEvent, delta?.kpiId, delta?.value, noop, scope)
        return when (outcome) {
            "DUPLICATE" -> {
                Metrics.counter("analytics.events", "outcome", "DUPLICATE").increment()
                ProjectionResult(false, "DUPLICATE", null)
            }
            "ACKNOWLEDGED" -> ProjectionResult(false, "ACKNOWLEDGED", null)
            "QUARANTINED" -> {
                Metrics.counter("analytics.events", "outcome", "QUARANTINED").increment()
                ProjectionResult(false, "QUARANTINED", null)
            }
            else -> ProjectionResult(true, "APPLIED", delta?.kpiId)
        }
    }

    private fun auditRejected(event: ProjectionEvent?, scope: AnalyticsScope?, outcome: String) {
        if (event != null && event.institutionId != null && scope != null) {
            recordOperation("INGEST", event.institutionId, event, scope, outcome)
        }
    }

    fun query(kpiId: String?, institutionId: UUID?, scope: AnalyticsScope?): KpiSnapshot {
        requireKpi(kpiId)
        val validKpiId = requireNotNull(kpiId)
        if (institutionId == null || scope == null || !scope.permits(institutionId)) {
            throw AnalyticsException("institution scope denied")
        }
        val snapshot = store.read(institutionId, validKpiId, clock.instant())
        Metrics.counter("analytics.kpi.queries", "kpi", validKpiId, "freshness", snapshot.freshness).increment()
        return snapshot
    }

    fun rebuild(institutionId: UUID?, scope: AnalyticsScope?, history: List<ProjectionEvent?>?) {
        if (institutionId == null || scope == null || !scope.permits(institutionId)) {
            throw AnalyticsException("institution scope denied")
        }
        if (history == null) {
            throw AnalyticsException("event history is required")
        }
        val effects = mutableListOf<AnalyticsStore.ProjectionEffect>()
        val seen = mutableSetOf<UUID>()
        for (event in history) {
            validateEvent(event)
            val validEvent = requireNotNull(event)
            if (institutionId != validEvent.institutionId) {
                throw AnalyticsException("event institution mismatch")
            }
            if (!seen.add(validEvent.eventId!!)) {
                throw AnalyticsException("duplicate rebuild event")
            }
            val delta = delta(validEvent)
            if (delta == null && !isNoop(validEvent)) {
                throw AnalyticsException("invalid rebuild event")
            }
            effects.add(AnalyticsStore.ProjectionEffect(validEvent, delta?.kpiId, delta?.value))
        }
        recordOperation("REBUILD", institutionId, null, scope, "RUNNING")
        try {
            store.rebuild(institutionId, effects)
        } catch (exception: RuntimeException) {
            recordOperation("REBUILD", institutionId, null, scope, "FAILED")
            throw exception
        }
        recordOperation("REBUILD", institutionId, null, scope, "SUCCEEDED")
    }

    fun replay(event: ProjectionEvent?, scope: AnalyticsScope?): ProjectionResult {
        if (scope == null || !scope.permitsGlobal()) {
            throw AnalyticsException("provider MFA and access reason required for replay")
        }
        validateEvent(event)
        val validEvent = requireNotNull(event)
        val institutionId = requireNotNull(validEvent.institutionId)
        recordOperation("REPLAY", institutionId, validEvent, scope, "STARTED")
        val result = try {
            if (!store.claimReplay(validEvent)) {
                ProjectionResult(false, "DUPLICATE", null).also {
                    recordOperation("REPLAY", institutionId, validEvent, scope, it.outcome)
                }
            } else {
                val delta = delta(validEvent)
                if (delta == null && isNoop(validEvent)) {
                    store.acknowledgeAndAudit(validEvent, scope)
                    ProjectionResult(false, "ACKNOWLEDGED", null).also { recordOperationMetric("REPLAY", it.outcome) }
                } else if (delta == null) {
                    store.quarantineAndAudit(validEvent, "UNKNOWN_EVENT_TYPE", scope, "REPLAY")
                    ProjectionResult(false, "QUARANTINED", null).also { recordOperationMetric("REPLAY", it.outcome) }
                } else {
                    store.applyAndAudit(institutionId, delta.kpiId, delta.value, validEvent, scope)
                    ProjectionResult(true, "APPLIED", delta.kpiId).also { recordOperationMetric("REPLAY", it.outcome) }
                }
            }
        } catch (exception: RuntimeException) {
            recordOperation("REPLAY", institutionId, validEvent, scope, "FAILED")
            throw exception
        }
        return result
    }

    private fun recordOperation(
        operation: String,
        institutionId: UUID,
        event: ProjectionEvent?,
        scope: AnalyticsScope,
        outcome: String,
    ) {
        store.operation(operation, institutionId, event, scope, outcome)
        recordOperationMetric(operation, outcome)
    }

    private fun recordOperationMetric(operation: String, outcome: String) {
        Metrics.counter("analytics.operations", "operation", operation, "outcome", outcome).increment()
    }

    @Serdeable
    data class ProjectionResult(val applied: Boolean, val outcome: String, val kpiId: String?)

    private data class KpiDelta(val kpiId: String, val value: BigDecimal)

    companion object {
        private val KPI_IDS = setOf(
            "application-conversion",
            "enrolment-total",
            "registration-completion",
            "attendance-shortage",
            "fees-demanded-collected-outstanding",
            "marks-completion",
            "results-published",
            "notices-delivered",
            "privacy-requests-completed",
        )
        private val PII_KEYS = setOf(
            "email",
            "phone",
            "name",
            "address",
            "document",
            "raw",
            "token",
            "secret",
            "sql",
        )

        private fun isNoop(event: ProjectionEvent): Boolean =
            ("attendance.marked" == event.type && event.data?.get("shortage") == false) ||
                ("finance.payment.updated" == event.type &&
                    event.data?.get("status").toString() in setOf("PENDING", "FAILED", "CANCELLED"))

        @JvmStatic
        fun freshness(lastEventAt: Instant?, now: Instant): String {
            if (lastEventAt == null) {
                return "NEVER"
            }
            return if (Duration.between(lastEventAt, now).seconds > 300) "STALE" else "FRESH"
        }

        private fun validateEvent(event: ProjectionEvent?) {
            if (event == null || event.eventId == null || event.type.isNullOrBlank() ||
                event.institutionId == null || event.occurredAt == null || event.correlationId == null
            ) {
                throw AnalyticsException("event identity and scope are required")
            }
            if (event.data == null || containsPiiMap(event.data)) {
                throw AnalyticsException("event payload is not privacy safe")
            }
        }

        private fun containsPiiMap(values: Map<*, *>): Boolean {
            for ((rawKey, value) in values) {
                val key = rawKey?.toString()?.lowercase(Locale.ROOT).orEmpty()
                if (PII_KEYS.any { key.contains(it) }) {
                    return true
                }
                if (value is Map<*, *> && containsPiiMap(value)) {
                    return true
                }
                if (value is Iterable<*>) {
                    for (item in value) {
                        if (item is Map<*, *> && containsPiiMap(item)) {
                            return true
                        }
                    }
                }
            }
            return false
        }

        private fun requireKpi(kpiId: String?) {
            if (kpiId == null || kpiId !in KPI_IDS) {
                throw AnalyticsException("unsupported KPI")
            }
        }

        private fun delta(event: ProjectionEvent): KpiDelta? =
            when (event.type) {
                "student.application.submitted" -> KpiDelta("application-conversion", BigDecimal.ONE)
                "student.enrolled" -> KpiDelta("enrolment-total", BigDecimal.ONE)
                "academics.registration.completed" -> KpiDelta("registration-completion", BigDecimal.ONE)
                "attendance.marked" ->
                    if (event.data?.get("shortage") == true) KpiDelta("attendance-shortage", BigDecimal.ONE) else null
                "finance.payment.updated" ->
                    if (event.data?.get("status") == "SUCCEEDED") amountDelta(event.data["amount"]) else null
                "assessment.marks.completed" -> KpiDelta("marks-completion", BigDecimal.ONE)
                "assessment.result.published" -> KpiDelta("results-published", BigDecimal.ONE)
                "communication.notice.delivered" -> KpiDelta("notices-delivered", BigDecimal.ONE)
                "privacy.request.completed" -> KpiDelta("privacy-requests-completed", BigDecimal.ONE)
                else -> null
            }

        private fun amountDelta(raw: Any?): KpiDelta? =
            amount(raw)?.let { KpiDelta("fees-demanded-collected-outstanding", it) }

        private fun amount(raw: Any?): BigDecimal? =
            when (raw) {
                is Number -> try {
                    BigDecimal(raw.toString()).takeIf { it.signum() > 0 }
                } catch (_: NumberFormatException) {
                    null
                }
                is String -> try {
                    BigDecimal(raw).takeIf { it.signum() > 0 }
                } catch (_: NumberFormatException) {
                    null
                }
                else -> null
            }
    }
}
