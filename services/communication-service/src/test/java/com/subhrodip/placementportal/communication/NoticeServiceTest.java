package com.subhrodip.placementportal.communication;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class NoticeServiceTest {
    private static final UUID INSTITUTION = UUID.randomUUID();
    private static final UUID CORRELATION = UUID.randomUUID();
    private static final Authentication OPERATOR = Authentication.build("operator", List.of("ROLE_OPERATOR"),
            Map.of("institution_id", INSTITUTION.toString()));

    @Test
    void publishesEmailAndSmsOnceAndEquivalentRetryIsStable() {
        InMemoryNoticeRepository repository = new InMemoryNoticeRepository();
        RecordingAdapter email = new RecordingAdapter(0);
        RecordingAdapter sms = new RecordingAdapter(0);
        NoticeService service = service(repository, email, sms);

        NoticeView first = service.publish(OPERATOR, "notice-1", CORRELATION.toString(), "term-start", "MFA_RECENT",
                command(new RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu"),
                        new RecipientCommand("student-2", NoticeChannel.SMS, "+919876543210")));
        NoticeView duplicate = service.publish(OPERATOR, "notice-1", CORRELATION.toString(), "term-start", "MFA_RECENT",
                command(new RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu"),
                        new RecipientCommand("student-2", NoticeChannel.SMS, "+919876543210")));

        assertEquals(NoticeState.SENT, first.state());
        assertEquals(first, duplicate);
        assertEquals(1, email.sent.size());
        assertEquals(1, sms.sent.size());
        assertEquals(3, repository.audits.size());
    }

    @Test
    void concurrentReplayConflictReturnsDurableNotice() {
        InMemoryNoticeRepository repository = new InMemoryNoticeRepository();
        NoticeService service = service(repository, new RecordingAdapter(0), new RecordingAdapter(0));
        NoticeView notice = service.publish(OPERATOR, "notice-replay-race", CORRELATION.toString(), "publish", "MFA_RECENT",
                command(new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu")));
        repository.replayConflict = true;

        assertEquals(notice, service.replay(OPERATOR, INSTITUTION, notice.noticeId(), "race-key", "replay", "MFA_RECENT"));
    }

    @Test
    void replayRejectsInvalidOrUnavailableIdempotency() {
        InMemoryNoticeRepository repository = new InMemoryNoticeRepository();
        NoticeService service = service(repository, new RecordingAdapter(0), new RecordingAdapter(0));
        NoticeView notice = service.publish(OPERATOR, "notice-replay-invalid", CORRELATION.toString(), "publish", "MFA_RECENT",
                command(new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu")));
        assertEquals(NoticeException.Code.INVALID_REQUEST, assertThrows(NoticeException.class,
                () -> service.replay(OPERATOR, INSTITUTION, notice.noticeId(), " ", "replay", "MFA_RECENT")).code());
        repository.replayFailure = NoticeException.Code.STORAGE_UNAVAILABLE;
        assertEquals(NoticeException.Code.STORAGE_UNAVAILABLE, assertThrows(NoticeException.class,
                () -> service.replay(OPERATOR, INSTITUTION, notice.noticeId(), "storage-key", "replay", "MFA_RECENT")).code());
    }

    @Test
    void replayConflictReturnsOriginalDurableNotice() {
        InMemoryNoticeRepository repository = new InMemoryNoticeRepository();
        NoticeService service = service(repository, new RecordingAdapter(0), new RecordingAdapter(0));
        NoticeView notice = service.publish(OPERATOR, "notice-replay-missing", CORRELATION.toString(), "publish", "MFA_RECENT",
                command(new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu")));
        repository.replayConflict = true;
        repository.removeOnReplayConflict = true;
        assertEquals(notice, service.replay(OPERATOR, INSTITUTION, notice.noticeId(), "missing-key", "replay", "MFA_RECENT"));
    }

    @Test
    void replayFailsClosedWhenFinalNoticeReadIsUnavailable() {
        InMemoryNoticeRepository repository = new InMemoryNoticeRepository();
        NoticeService service = service(repository, new RecordingAdapter(3), new RecordingAdapter(0));
        NoticeView notice = service.publish(OPERATOR, "notice-replay-final-read", CORRELATION.toString(), "publish", "MFA_RECENT",
                command(new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu")));
        repository.removeAfterAttempt = true;
        assertEquals(NoticeException.Code.STORAGE_UNAVAILABLE, assertThrows(NoticeException.class,
                () -> service.replay(OPERATOR, INSTITUTION, notice.noticeId(), "replay", "MFA_RECENT")).code());
    }

    @Test
    void replayRejectsMalformedIdempotencyKey() {
        NoticeService service = service(new InMemoryNoticeRepository(), new RecordingAdapter(0), new RecordingAdapter(0));
        UUID noticeId = UUID.randomUUID();
        assertThrows(NoticeException.class,
                () -> service.replay(OPERATOR, INSTITUTION, noticeId, " ", "replay", "MFA_RECENT"));
    }

    @Test
    void persistsTraceparentAcrossNoticeAndAuditEntries() {
        InMemoryNoticeRepository repository = new InMemoryNoticeRepository();
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        NoticeView view = new NoticeService(repository, new DirectAudienceResolver(),
                new RecordingAdapter(0), new RecordingAdapter(0)).publish(OPERATOR, "trace-persisted",
                CORRELATION.toString(), traceparent, "trace-test", "MFA_RECENT",
                command(new RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu")));

        assertEquals(traceparent, repository.notices.get(view.noticeId()).traceparent());
        assertEquals(traceparent, repository.audits.getFirst().traceparent());
    }

    @Test
    void changedIdempotencyIntentAndCrossTenantAreDenied() {
        InMemoryNoticeRepository repository = new InMemoryNoticeRepository();
        NoticeService service = service(repository, new RecordingAdapter(0), new RecordingAdapter(0));
        service.publish(OPERATOR, "notice-2", CORRELATION.toString(), "reason", "MFA_RECENT",
                command(new RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu")));

        NoticeException conflict = assertThrows(NoticeException.class, () -> service.publish(OPERATOR, "notice-2",
                CORRELATION.toString(), "reason", "MFA_RECENT", new NoticeCommand(INSTITUTION, "welcome", 2,
                        "students", "Changed", "body", List.of(new RecipientCommand("student-1", NoticeChannel.EMAIL,
                        "student@example.edu")))));
        assertEquals(NoticeException.Code.IDEMPOTENCY_CONFLICT, conflict.code());
        Authentication other = Authentication.build("operator", List.of("ROLE_OPERATOR"),
                Map.of("institution_id", UUID.randomUUID().toString()));
        assertEquals(NoticeException.Code.FORBIDDEN, assertThrows(NoticeException.class,
                () -> service.publish(other, "notice-3", CORRELATION.toString(), "reason", "MFA_RECENT",
                        command(new RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu")))).code());
    }

    @Test
    void adapterFailureReachesDlqAndAuthorizedReplayRecovers() {
        InMemoryNoticeRepository repository = new InMemoryNoticeRepository();
        RecordingAdapter email = new RecordingAdapter(3);
        NoticeService service = service(repository, email, new RecordingAdapter(0));
        NoticeView failed = service.publish(OPERATOR, "notice-4", CORRELATION.toString(), "failure-test", "MFA_RECENT",
                command(new RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu")));
        assertEquals(NoticeState.DLQ, failed.state());
        assertEquals(0, email.sent.size());
        NoticeView replayed = service.replay(OPERATOR, INSTITUTION, failed.noticeId(), "replay-test", "MFA_RECENT");
        assertEquals(NoticeState.SENT, replayed.state());
        assertEquals(1, email.sent.size());
        assertEquals(1, service.replay(OPERATOR, INSTITUTION, failed.noticeId(), "replay-again", "MFA_RECENT").sentCount());
    }

    @Test
    void replayIdempotencyKeyPreventsDuplicateReplayWork() {
        InMemoryNoticeRepository repository = new InMemoryNoticeRepository();
        NoticeService service = service(repository, new RecordingAdapter(0), new RecordingAdapter(0));
        NoticeView notice = service.publish(OPERATOR, "notice-replay-key", CORRELATION.toString(), "publish", "MFA_RECENT",
                command(new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu")));

        NoticeView first = service.replay(OPERATOR, INSTITUTION, notice.noticeId(), "replay-key", "replay", "MFA_RECENT");
        NoticeView duplicate = service.replay(OPERATOR, INSTITUTION, notice.noticeId(), "replay-key", "replay-again", "MFA_RECENT");

        assertEquals(first, duplicate);
        assertEquals(3, repository.audits.size());
    }

    @Test
    void missingReasonMfaOrRoleFailsClosed() {
        NoticeService service = service(new InMemoryNoticeRepository(), new RecordingAdapter(0), new RecordingAdapter(0));
        Authentication noRole = Authentication.build("subject", List.of(), Map.of("institution_id", INSTITUTION.toString()));
        assertEquals(NoticeException.Code.FORBIDDEN, assertThrows(NoticeException.class,
                () -> service.publish(noRole, "notice-5", CORRELATION.toString(), "reason", "MFA_RECENT", command(
                        new RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu")))).code());
        assertEquals(NoticeException.Code.FORBIDDEN, assertThrows(NoticeException.class,
                () -> service.publish(OPERATOR, "notice-6", CORRELATION.toString(), "", "MFA_RECENT", command(
                        new RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu")))).code());
        assertEquals(NoticeException.Code.FORBIDDEN, assertThrows(NoticeException.class,
                () -> service.publish(OPERATOR, "notice-7", CORRELATION.toString(), "reason", "STALE", command(
                        new RecipientCommand("student-1", NoticeChannel.EMAIL, "student@example.edu")))).code());
    }

    @Test
    void partialAndPendingViewsRemainAccurateAndUnexpectedAdapterErrorsPropagate() {
        InMemoryNoticeRepository repository = new InMemoryNoticeRepository();
        RecordingAdapter failing = new RecordingAdapter(1);
        failing.failureCode = NoticeException.Code.INVALID_REQUEST;
        NoticeService service = service(repository, failing, new RecordingAdapter(0));
        assertEquals(NoticeException.Code.INVALID_REQUEST, assertThrows(NoticeException.class,
                () -> service.publish(OPERATOR, "notice-8", CORRELATION.toString(), "reason", "MFA_RECENT",
                        command(new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu")))).code());

        UUID noticeId = UUID.randomUUID();
        repository.insert(new StoredNotice(noticeId, INSTITUTION, "manual", "manual-fingerprint", "welcome", 1,
                "students", "Subject", "Body", NoticeState.PENDING, CORRELATION, "operator",
                Instant.now(), List.of(
                new StoredRecipient(UUID.randomUUID(), "student", NoticeChannel.EMAIL, "student@example.edu",
                        DeliveryState.FAILED, 1, null),
                new StoredRecipient(UUID.randomUUID(), "student2", NoticeChannel.SMS, "+919876543210",
                        DeliveryState.PENDING, 0, null))));
        assertEquals(NoticeState.PARTIAL, service.find(OPERATOR, INSTITUTION, noticeId, "read", "MFA_RECENT").state());
    }

    @Test
    void concurrentEquivalentInsertReturnsTheCommittedNotice() {
        InMemoryNoticeRepository committed = new InMemoryNoticeRepository();
        NoticeCommand command = command(new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"));
        StoredNotice prior = new StoredNotice(UUID.randomUUID(), INSTITUTION, "race-key",
                NoticeValidator.fingerprint(command), command.templateName(), command.templateVersion(), command.audience(),
                command.subject(), command.body(), NoticeState.SENT, CORRELATION, OPERATOR.getName(), Instant.now(),
                List.of(new StoredRecipient(UUID.randomUUID(), "student", NoticeChannel.EMAIL, "student@example.edu",
                        DeliveryState.SENT, 1, "test")));
        committed.insert(prior);
        for (NoticeException.Code insertFailure : List.of(NoticeException.Code.IDEMPOTENCY_CONFLICT,
                NoticeException.Code.STORAGE_UNAVAILABLE)) {
            NoticeRepository racing = new NoticeRepository() {
                boolean firstLookup = true;

                @Override
                public Optional<StoredNotice> findByIdempotency(UUID institutionId, String key) {
                    if (firstLookup) {
                        firstLookup = false;
                        return Optional.empty();
                    }
                    return committed.findByIdempotency(institutionId, key);
                }

                @Override
                public Optional<StoredNotice> findById(UUID institutionId, UUID noticeId) {
                    return committed.findById(institutionId, noticeId);
                }

                @Override
                public boolean replayRecorded(UUID institutionId, UUID noticeId, String idempotencyKey) {
                    return committed.replayRecorded(institutionId, noticeId, idempotencyKey);
                }

                @Override
                public void recordReplay(UUID institutionId, UUID noticeId, String idempotencyKey) {
                    committed.recordReplay(institutionId, noticeId, idempotencyKey);
                }

                @Override
                public void insert(StoredNotice notice) {
                    throw new NoticeException(insertFailure);
                }

                @Override
                public void recordAttempt(UUID noticeId, UUID recipientId, DeliveryState state, int attempts,
                                          String externalReference) {
                    committed.recordAttempt(noticeId, recipientId, state, attempts, externalReference);
                }

                @Override
                public void appendAudit(AuditEntry entry) {
                    committed.appendAudit(entry);
                }

                @Override
                public String latestIntegrityHash(UUID institutionId) {
                    return committed.latestIntegrityHash(institutionId);
                }
            };
            NoticeService service = new NoticeService(racing, new DirectAudienceResolver(), new RecordingAdapter(0),
                    new RecordingAdapter(0));
            if (insertFailure == NoticeException.Code.IDEMPOTENCY_CONFLICT) {
                assertEquals(prior.noticeId(), service.publish(OPERATOR, "race-key", CORRELATION.toString(),
                        "race", "MFA_RECENT", command).noticeId());
            } else {
                assertEquals(insertFailure, assertThrows(NoticeException.class, () -> service.publish(OPERATOR,
                        "race-key", CORRELATION.toString(), "race", "MFA_RECENT", command)).code());
            }
        }
    }

    private static NoticeService service(InMemoryNoticeRepository repository, DeliveryAdapter email,
                                         DeliveryAdapter sms) {
        return new NoticeService(repository, new DirectAudienceResolver(), email, sms);
    }

    private static NoticeCommand command(RecipientCommand... recipients) {
        return new NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "Synthetic notice",
                List.of(recipients));
    }
}
