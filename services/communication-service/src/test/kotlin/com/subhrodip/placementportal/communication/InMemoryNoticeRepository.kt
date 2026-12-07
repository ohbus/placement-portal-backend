package com.subhrodip.placementportal.communication

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.util.HexFormat
import java.util.Optional
import java.util.UUID

internal class InMemoryNoticeRepository : NoticeRepository {
    val notices: MutableMap<UUID, StoredNotice> = HashMap()
    val audits: MutableList<AuditEntry> = ArrayList()
    val replays: MutableMap<String, Boolean> = HashMap()
    var replayConflict: Boolean = false
    var replayFailure: NoticeException.Code? = null
    var removeOnReplayConflict: Boolean = false
    var removeAfterAttempt: Boolean = false

    override fun findByIdempotency(institutionId: UUID, idempotencyKey: String): Optional<StoredNotice> {
        return Optional.ofNullable(
            notices.values.firstOrNull { notice ->
                notice.institutionId() == institutionId && notice.idempotencyKey() == idempotencyKey
            }
        )
    }

    override fun findById(institutionId: UUID, noticeId: UUID): Optional<StoredNotice> {
        return Optional.ofNullable(notices[noticeId]).filter { notice -> notice.institutionId() == institutionId }
    }

    override fun replayRecorded(institutionId: UUID, noticeId: UUID, idempotencyKey: String): Boolean {
        return replays.containsKey(replayKey(institutionId, noticeId, idempotencyKey))
    }

    override fun recordReplay(institutionId: UUID, noticeId: UUID, idempotencyKey: String) {
        replayFailure?.let { throw NoticeException(it) }
        if (replayConflict) {
            if (removeOnReplayConflict) {
                notices.remove(noticeId)
            }
            throw NoticeException(NoticeException.Code.IDEMPOTENCY_CONFLICT)
        }
        if (replays.putIfAbsent(replayKey(institutionId, noticeId, idempotencyKey), true) != null) {
            throw NoticeException(NoticeException.Code.IDEMPOTENCY_CONFLICT)
        }
    }

    override fun insert(notice: StoredNotice) {
        if (findByIdempotency(notice.institutionId(), notice.idempotencyKey()).isPresent) {
            throw NoticeException(NoticeException.Code.IDEMPOTENCY_CONFLICT)
        }
        notices[notice.noticeId()] = notice
    }

    override fun recordAttempt(
        noticeId: UUID,
        recipientId: UUID,
        state: DeliveryState,
        attempts: Int,
        externalReference: String?
    ) {
        val notice = notices[noticeId]!!
        val recipients = notice.recipients().map { recipient ->
            if (recipient.recipientId() == recipientId) {
                StoredRecipient(
                    recipient.recipientId(),
                    recipient.subjectReference(),
                    recipient.channel(),
                    recipient.destination(),
                    state,
                    attempts,
                    externalReference
                )
            } else {
                recipient
            }
        }
        notices[noticeId] = StoredNotice(
            notice.noticeId(),
            notice.institutionId(),
            notice.idempotencyKey(),
            notice.fingerprint(),
            notice.templateName(),
            notice.templateVersion(),
            notice.audience(),
            notice.subject(),
            notice.body(),
            notice.state(),
            notice.correlationId(),
            notice.traceparent(),
            notice.actorReference(),
            notice.createdAt(),
            recipients
        )
        if (removeAfterAttempt) {
            notices.remove(noticeId)
        }
    }

    override fun appendAudit(entry: AuditEntry) {
        audits.add(entry)
    }

    @Synchronized
    override fun appendChainedAudit(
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
    ) {
        val previous = latestIntegrityHash(institutionId)
        val integrityHash = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest("$previous|$digestPayload".toByteArray(StandardCharsets.UTF_8))
        )
        audits.add(
            AuditEntry(
                UUID.randomUUID(), institutionId, noticeId, actorReference, action, outcome,
                reason, correlationId, traceparent, occurredAt, previous, integrityHash
            )
        )
    }

    override fun latestIntegrityHash(institutionId: UUID): String {
        return audits.lastOrNull { entry -> entry.institutionId() == institutionId }?.integrityHash() ?: ""
    }

    override fun searchAudit(institutionId: UUID, limit: Int, offset: Int): List<AuditEntry> {
        return audits.filter { entry -> entry.institutionId() == institutionId }
            .drop(offset)
            .take(limit)
    }

    private fun replayKey(institutionId: UUID, noticeId: UUID, idempotencyKey: String): String {
        return "$institutionId|$noticeId|$idempotencyKey"
    }
}
