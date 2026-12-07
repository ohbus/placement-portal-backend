package com.subhrodip.placementportal.communication

import java.time.Instant
import java.util.Optional
import java.util.UUID

interface NoticeRepository {
    fun findByIdempotency(institutionId: UUID, idempotencyKey: String): Optional<StoredNotice>
    fun findById(institutionId: UUID, noticeId: UUID): Optional<StoredNotice>
    fun replayRecorded(institutionId: UUID, noticeId: UUID, idempotencyKey: String): Boolean
    fun recordReplay(institutionId: UUID, noticeId: UUID, idempotencyKey: String)
    fun insert(notice: StoredNotice)
    fun recordAttempt(noticeId: UUID, recipientId: UUID, state: DeliveryState, attempts: Int, externalReference: String?)
    fun appendAudit(entry: AuditEntry)
    fun latestIntegrityHash(institutionId: UUID): String
    fun appendChainedAudit(
        institutionId: UUID,
        noticeId: UUID?,
        actorReference: String,
        action: String,
        outcome: String,
        reason: String,
        correlationId: UUID,
        traceparent: String?,
        occurredAt: Instant,
        digestPayload: String
    )
    fun searchAudit(institutionId: UUID, limit: Int, offset: Int): List<AuditEntry> =
        throw NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE)
}
