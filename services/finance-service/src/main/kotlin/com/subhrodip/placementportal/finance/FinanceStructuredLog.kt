package com.subhrodip.placementportal.finance

import java.util.UUID

/** Builds bounded finance log messages without business payloads or exception text. */
internal object FinanceStructuredLog {
    private val traceparent = Regex("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$")

    @JvmStatic
    fun payment(outcome: String?, institutionId: UUID?, demandId: UUID?, paymentId: UUID?, correlationId: UUID?, traceparentValue: String?) =
        "finance_payment outcome=${bounded(outcome)} institution_id=${bounded(institutionId)} demand_id=${bounded(demandId)} payment_id=${bounded(paymentId)} correlation_id=${bounded(correlationId)} traceparent=${boundedTrace(traceparentValue)}"

    @JvmStatic
    fun accountingDelivery(outcome: String?, institutionId: UUID?, demandId: UUID?, eventId: UUID?, correlationId: UUID?, traceparentValue: String?) =
        "finance_accounting_delivery outcome=${bounded(outcome)} institution_id=${bounded(institutionId)} demand_id=${bounded(demandId)} event_id=${bounded(eventId)} correlation_id=${bounded(correlationId)} traceparent=${boundedTrace(traceparentValue)}"

    private fun bounded(value: Any?) = value?.toString() ?: "absent"
    private fun boundedTrace(value: String?) = if (value != null && traceparent.matches(value)) value else "absent"
}
