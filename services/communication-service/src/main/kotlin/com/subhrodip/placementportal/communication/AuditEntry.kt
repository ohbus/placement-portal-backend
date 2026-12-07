package com.subhrodip.placementportal.communication

import java.time.Instant
import java.util.UUID

data class AuditEntry(
    val eventId: UUID,
    val institutionId: UUID,
    val noticeId: UUID?,
    val actorReference: String,
    val action: String,
    val outcome: String,
    val reason: String,
    val correlationId: UUID,
    val traceparent: String?,
    val occurredAt: Instant,
    val previousIntegrityHash: String?,
    val integrityHash: String?
) {
    fun eventId() = eventId
    fun institutionId() = institutionId
    fun noticeId() = noticeId
    fun actorReference() = actorReference
    fun action() = action
    fun outcome() = outcome
    fun reason() = reason
    fun correlationId() = correlationId
    fun traceparent() = traceparent
    fun occurredAt() = occurredAt
    fun previousIntegrityHash() = previousIntegrityHash
    fun integrityHash() = integrityHash

    constructor(eventId: UUID, institutionId: UUID, noticeId: UUID, actorReference: String, action: String,
                outcome: String, reason: String, correlationId: UUID, occurredAt: Instant,
                previousIntegrityHash: String?, integrityHash: String?) : this(
        eventId, institutionId, noticeId, actorReference, action, outcome, reason, correlationId, null,
        occurredAt, previousIntegrityHash, integrityHash
    )
}
