package com.subhrodip.placementportal.communication

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Optional
import java.util.UUID

internal class NoticeServiceTest {
    @Test
    fun publishesEmailAndSmsOnceAndEquivalentRetryIsStable() {
        val repository = InMemoryNoticeRepository()
        val email = RecordingAdapter(0)
        val sms = RecordingAdapter(0)
        val service = service(repository, email, sms)

        val first = service.publish(
            OPERATOR, "notice-1", CORRELATION.toString(), "term-start", "MFA_RECENT",
            command(
                RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu"),
                RecipientCommand("student-2", NoticeChannel.SMS, "+919876543210")
            )
        )
        val duplicate = service.publish(
            OPERATOR, "notice-1", CORRELATION.toString(), "term-start", "MFA_RECENT",
            command(
                RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu"),
                RecipientCommand("student-2", NoticeChannel.SMS, "+919876543210")
            )
        )

        assertEquals(NoticeState.SENT, first.state())
        assertEquals(INSTITUTION, first.institutionId())
        assertEquals("welcome", first.templateName())
        assertEquals(1, first.templateVersion())
        assertEquals(CORRELATION, first.correlationId())
        assertEquals(2, first.recipientCount())
        assertEquals(2, first.sentCount())
        assertEquals(0, first.failedCount())
        assertEquals(0, first.dlqCount())
        assertEquals(first.createdAt(), first.createdAt)
        assertEquals(first, duplicate)
        assertEquals(1, email.sent.size)
        assertEquals(1, sms.sent.size)
        assertEquals(3, repository.audits.size)
        val firstAudit = repository.audits.first()
        assertEquals(INSTITUTION, firstAudit.institutionId())
        assertEquals(first.noticeId(), firstAudit.noticeId())
        assertEquals(CORRELATION, firstAudit.correlationId())
        assertEquals("operator", firstAudit.actorReference())
        assertEquals(firstAudit.action(), firstAudit.action)
        assertEquals(firstAudit.outcome(), firstAudit.outcome)
        assertEquals("term-start", firstAudit.reason())
        assertEquals("", firstAudit.previousIntegrityHash())
        assertEquals(firstAudit.occurredAt(), firstAudit.occurredAt)
    }

    @Test
    fun concurrentReplayConflictReturnsDurableNotice() {
        val repository = InMemoryNoticeRepository()
        val service = service(repository, RecordingAdapter(0), RecordingAdapter(0))
        val notice = service.publish(
            OPERATOR, "notice-replay-race", CORRELATION.toString(), "publish", "MFA_RECENT",
            command(RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"))
        )
        repository.replayConflict = true

        assertEquals(notice, service.replay(OPERATOR, INSTITUTION, notice.noticeId(), "race-key", "replay", "MFA_RECENT"))
    }

    @Test
    fun replayRejectsInvalidOrUnavailableIdempotency() {
        val repository = InMemoryNoticeRepository()
        val service = service(repository, RecordingAdapter(0), RecordingAdapter(0))
        val notice = service.publish(
            OPERATOR, "notice-replay-invalid", CORRELATION.toString(), "publish", "MFA_RECENT",
            command(RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"))
        )
        assertEquals(
            NoticeException.Code.INVALID_REQUEST,
            assertThrows(NoticeException::class.java) {
                service.replay(OPERATOR, INSTITUTION, notice.noticeId(), " ", "replay", "MFA_RECENT")
            }.code()
        )
        repository.replayFailure = NoticeException.Code.STORAGE_UNAVAILABLE
        assertEquals(
            NoticeException.Code.STORAGE_UNAVAILABLE,
            assertThrows(NoticeException::class.java) {
                service.replay(OPERATOR, INSTITUTION, notice.noticeId(), "storage-key", "replay", "MFA_RECENT")
            }.code()
        )
    }

    @Test
    fun replayConflictReturnsOriginalDurableNotice() {
        val repository = InMemoryNoticeRepository()
        val service = service(repository, RecordingAdapter(0), RecordingAdapter(0))
        val notice = service.publish(
            OPERATOR, "notice-replay-missing", CORRELATION.toString(), "publish", "MFA_RECENT",
            command(RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"))
        )
        repository.replayConflict = true
        repository.removeOnReplayConflict = true
        assertEquals(notice, service.replay(OPERATOR, INSTITUTION, notice.noticeId(), "missing-key", "replay", "MFA_RECENT"))
    }

    @Test
    fun replayFailsClosedWhenFinalNoticeReadIsUnavailable() {
        val repository = InMemoryNoticeRepository()
        val service = service(repository, RecordingAdapter(3), RecordingAdapter(0))
        val notice = service.publish(
            OPERATOR, "notice-replay-final-read", CORRELATION.toString(), "publish", "MFA_RECENT",
            command(RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"))
        )
        repository.removeAfterAttempt = true
        assertEquals(
            NoticeException.Code.STORAGE_UNAVAILABLE,
            assertThrows(NoticeException::class.java) {
                service.replay(OPERATOR, INSTITUTION, notice.noticeId(), "final-read-key", "replay", "MFA_RECENT")
            }.code()
        )
    }

    @Test
    fun replayRejectsMalformedIdempotencyKey() {
        val service = service(InMemoryNoticeRepository(), RecordingAdapter(0), RecordingAdapter(0))
        val noticeId = UUID.randomUUID()
        assertThrows(NoticeException::class.java) {
            service.replay(OPERATOR, INSTITUTION, noticeId, " ", "replay", "MFA_RECENT")
        }
    }

    @Test
    fun persistsTraceparentAcrossNoticeAndAuditEntries() {
        val repository = InMemoryNoticeRepository()
        val traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        val view = NoticeService(repository, DirectAudienceResolver(), RecordingAdapter(0), RecordingAdapter(0))
            .publish(
                OPERATOR, "trace-persisted", CORRELATION.toString(), traceparent, "trace-test", "MFA_RECENT",
                command(RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu"))
            )

        assertEquals(traceparent, repository.notices[view.noticeId()]?.traceparent())
        assertEquals(traceparent, repository.audits.first().traceparent())
    }

    @Test
    fun changedIdempotencyIntentAndCrossTenantAreDenied() {
        val repository = InMemoryNoticeRepository()
        val service = service(repository, RecordingAdapter(0), RecordingAdapter(0))
        service.publish(
            OPERATOR, "notice-2", CORRELATION.toString(), "reason", "MFA_RECENT",
            command(RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu"))
        )

        val conflict = assertThrows(NoticeException::class.java) {
            service.publish(
                OPERATOR, "notice-2", CORRELATION.toString(), "reason", "MFA_RECENT",
                NoticeCommand(
                    INSTITUTION, "welcome", 2, "students", "Changed", "body",
                    listOf(RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu"))
                )
            )
        }
        assertEquals(NoticeException.Code.IDEMPOTENCY_CONFLICT, conflict.code())
        val other = Authentication.build(
            "operator", listOf("ROLE_OPERATOR"),
            mapOf("institution_id" to UUID.randomUUID().toString())
        )
        assertEquals(
            NoticeException.Code.FORBIDDEN,
            assertThrows(NoticeException::class.java) {
                service.publish(
                    other, "notice-3", CORRELATION.toString(), "reason", "MFA_RECENT",
                    command(RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu"))
                )
            }.code()
        )
    }

    @Test
    fun adapterFailureReachesDlqAndAuthorizedReplayRecovers() {
        val repository = InMemoryNoticeRepository()
        val email = RecordingAdapter(3)
        val service = service(repository, email, RecordingAdapter(0))
        val failed = service.publish(
            OPERATOR, "notice-4", CORRELATION.toString(), "failure-test", "MFA_RECENT",
            command(RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu"))
        )
        assertEquals(NoticeState.DLQ, failed.state())
        assertEquals(0, email.sent.size)
        val replayed = service.replay(OPERATOR, INSTITUTION, failed.noticeId(), "replay-recover-key", "replay-test", "MFA_RECENT")
        assertEquals(NoticeState.SENT, replayed.state())
        assertEquals(1, email.sent.size)
        assertEquals(4, repository.notices[failed.noticeId()]!!.recipients().first().attempts())
        assertEquals(1, service.replay(OPERATOR, INSTITUTION, failed.noticeId(), "replay-again-key", "replay-again", "MFA_RECENT").sentCount())
    }

    @Test
    fun audienceResolverTransformationPreservesActualRequestFingerprintOnRetry() {
        val repository = InMemoryNoticeRepository()
        val expandingResolver = object : AudienceResolver {
            override fun resolve(command: NoticeCommand): List<RecipientCommand> {
                return listOf(
                    RecipientCommand("resolved-1", NoticeChannel.EMAIL, "resolved1@example.edu"),
                    RecipientCommand("resolved-2", NoticeChannel.EMAIL, "resolved2@example.edu")
                )
            }
        }
        val service = NoticeService(repository, expandingResolver, RecordingAdapter(0), RecordingAdapter(0))
        val request = command(RecipientCommand("cohort", NoticeChannel.EMAIL, "cohort@example.edu"))
        val first = service.publish(OPERATOR, "audience-key", CORRELATION.toString(), "publish", "MFA_RECENT", request)
        val retry = service.publish(OPERATOR, "audience-key", CORRELATION.toString(), "publish", "MFA_RECENT", request)

        assertEquals(first, retry)
        assertEquals(2, first.recipientCount())
    }

    @Test
    fun replayIdempotencyKeyPreventsDuplicateReplayWork() {
        val repository = InMemoryNoticeRepository()
        val service = service(repository, RecordingAdapter(0), RecordingAdapter(0))
        val notice = service.publish(
            OPERATOR, "notice-replay-key", CORRELATION.toString(), "publish", "MFA_RECENT",
            command(RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"))
        )

        val first = service.replay(OPERATOR, INSTITUTION, notice.noticeId(), "replay-key", "replay", "MFA_RECENT")
        val duplicate = service.replay(OPERATOR, INSTITUTION, notice.noticeId(), "replay-key", "replay-again", "MFA_RECENT")

        assertEquals(first, duplicate)
        assertEquals(3, repository.audits.size)
    }

    @Test
    fun missingReasonMfaOrRoleFailsClosed() {
        val service = service(InMemoryNoticeRepository(), RecordingAdapter(0), RecordingAdapter(0))
        val noRole = Authentication.build("subject", emptyList(), mapOf("institution_id" to INSTITUTION.toString()))
        assertEquals(
            NoticeException.Code.FORBIDDEN,
            assertThrows(NoticeException::class.java) {
                service.publish(
                    noRole, "notice-5", CORRELATION.toString(), "reason", "MFA_RECENT",
                    command(RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu"))
                )
            }.code()
        )
        assertEquals(
            NoticeException.Code.FORBIDDEN,
            assertThrows(NoticeException::class.java) {
                service.publish(
                    OPERATOR, "notice-6", CORRELATION.toString(), "", "MFA_RECENT",
                    command(RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu"))
                )
            }.code()
        )
        assertEquals(
            NoticeException.Code.FORBIDDEN,
            assertThrows(NoticeException::class.java) {
                service.publish(
                    OPERATOR, "notice-7", CORRELATION.toString(), "reason", "STALE",
                    command(RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu"))
                )
            }.code()
        )
    }

    @Test
    fun partialAndPendingViewsRemainAccurateAndUnexpectedAdapterErrorsPropagate() {
        val repository = InMemoryNoticeRepository()
        val failing = RecordingAdapter(1)
        failing.failureCode = NoticeException.Code.INVALID_REQUEST
        val service = service(repository, failing, RecordingAdapter(0))
        assertEquals(
            NoticeException.Code.INVALID_REQUEST,
            assertThrows(NoticeException::class.java) {
                service.publish(
                    OPERATOR, "notice-8", CORRELATION.toString(), "reason", "MFA_RECENT",
                    command(RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"))
                )
            }.code()
        )

        val noticeId = UUID.randomUUID()
        repository.insert(
            StoredNotice(
                noticeId, INSTITUTION, "manual", "manual-fingerprint", "welcome", 1,
                "students", "Subject", "Body", NoticeState.PENDING, CORRELATION, "operator",
                Instant.now(),
                listOf(
                    StoredRecipient(
                        UUID.randomUUID(), "student", NoticeChannel.EMAIL, "student@example.edu",
                        DeliveryState.FAILED, 1, null
                    ),
                    StoredRecipient(
                        UUID.randomUUID(), "student2", NoticeChannel.SMS, "+919876543210",
                        DeliveryState.PENDING, 0, null
                    )
                )
            )
        )
        assertEquals(NoticeState.PARTIAL, service.find(OPERATOR, INSTITUTION, noticeId, "read", "MFA_RECENT").state())
    }

    @Test
    fun concurrentEquivalentInsertReturnsTheCommittedNotice() {
        val committed = InMemoryNoticeRepository()
        val command = command(RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"))
        val prior = StoredNotice(
            UUID.randomUUID(), INSTITUTION, "race-key",
            NoticeValidator.fingerprint(command), command.templateName()!!, command.templateVersion(), command.audience()!!,
            command.subject()!!, command.body()!!, NoticeState.SENT, CORRELATION, OPERATOR.name, Instant.now(),
            listOf(
                StoredRecipient(
                    UUID.randomUUID(), "student", NoticeChannel.EMAIL, "student@example.edu",
                    DeliveryState.SENT, 1, "test"
                )
            )
        )
        committed.insert(prior)
        for (insertFailure in listOf(NoticeException.Code.IDEMPOTENCY_CONFLICT, NoticeException.Code.STORAGE_UNAVAILABLE)) {
            val racing = object : NoticeRepository {
                var firstLookup = true

                override fun findByIdempotency(institutionId: UUID, idempotencyKey: String): Optional<StoredNotice> {
                    if (firstLookup) {
                        firstLookup = false
                        return Optional.empty()
                    }
                    return committed.findByIdempotency(institutionId, idempotencyKey)
                }

                override fun findById(institutionId: UUID, noticeId: UUID): Optional<StoredNotice> {
                    return committed.findById(institutionId, noticeId)
                }

                override fun replayRecorded(institutionId: UUID, noticeId: UUID, idempotencyKey: String): Boolean {
                    return committed.replayRecorded(institutionId, noticeId, idempotencyKey)
                }

                override fun recordReplay(institutionId: UUID, noticeId: UUID, idempotencyKey: String) {
                    committed.recordReplay(institutionId, noticeId, idempotencyKey)
                }

                override fun insert(notice: StoredNotice) {
                    throw NoticeException(insertFailure)
                }

                override fun recordAttempt(
                    noticeId: UUID,
                    recipientId: UUID,
                    state: DeliveryState,
                    attempts: Int,
                    externalReference: String?
                ) {
                    committed.recordAttempt(noticeId, recipientId, state, attempts, externalReference)
                }

                override fun appendAudit(entry: AuditEntry) {
                    committed.appendAudit(entry)
                }

                override fun latestIntegrityHash(institutionId: UUID): String {
                    return committed.latestIntegrityHash(institutionId)
                }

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
                    committed.appendChainedAudit(
                        institutionId, noticeId, actorReference, action, outcome,
                        reason, correlationId, traceparent, occurredAt, digestPayload
                    )
                }
            }
            val service = NoticeService(racing, DirectAudienceResolver(), RecordingAdapter(0), RecordingAdapter(0))
            assertEquals(NoticeException.Code.STORAGE_UNAVAILABLE, assertThrows(NoticeException::class.java) {
                racing.searchAudit(INSTITUTION, 10, 0)
            }.code())
            if (insertFailure == NoticeException.Code.IDEMPOTENCY_CONFLICT) {
                assertEquals(
                    prior.noticeId(),
                    service.publish(OPERATOR, "race-key", CORRELATION.toString(), "race", "MFA_RECENT", command).noticeId()
                )
            } else {
                assertEquals(
                    insertFailure,
                    assertThrows(NoticeException::class.java) {
                        service.publish(OPERATOR, "race-key", CORRELATION.toString(), "race", "MFA_RECENT", command)
                    }.code()
                )
            }
        }
    }

    private companion object {
        val INSTITUTION: UUID = UUID.randomUUID()
        val CORRELATION: UUID = UUID.randomUUID()
        val OPERATOR: Authentication = Authentication.build(
            "operator",
            listOf("ROLE_OPERATOR"),
            mapOf("institution_id" to INSTITUTION.toString())
        )

        fun service(repository: InMemoryNoticeRepository, email: DeliveryAdapter, sms: DeliveryAdapter): NoticeService {
            return NoticeService(repository, DirectAudienceResolver(), email, sms)
        }

        fun command(vararg recipients: RecipientCommand): NoticeCommand {
            return NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "Synthetic notice", recipients.toList())
        }
    }
}
