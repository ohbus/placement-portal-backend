package com.subhrodip.placementportal.communication

import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

@Serdeable
data class DeliveryAuditView(
    val eventId: UUID,
    val noticeId: UUID?,
    val action: String,
    val outcome: String,
    val correlationId: UUID,
    val traceparent: String?,
    val occurredAt: Instant,
    val integrityHash: String?
) {
    fun eventId() = eventId
    fun noticeId() = noticeId
    fun action() = action
    fun outcome() = outcome
    fun correlationId() = correlationId
    fun traceparent() = traceparent
    fun occurredAt() = occurredAt
    fun integrityHash() = integrityHash

    companion object {
        @JvmStatic
        fun from(entry: AuditEntry) = DeliveryAuditView(
            entry.eventId, entry.noticeId, entry.action, entry.outcome,
            entry.correlationId, entry.traceparent, entry.occurredAt, entry.integrityHash
        )
    }
}
