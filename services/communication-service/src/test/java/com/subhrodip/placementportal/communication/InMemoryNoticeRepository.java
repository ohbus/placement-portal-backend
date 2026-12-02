package com.subhrodip.placementportal.communication;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

final class InMemoryNoticeRepository implements NoticeRepository {
    final Map<UUID, StoredNotice> notices = new HashMap<>();
    final List<AuditEntry> audits = new ArrayList<>();
    final Map<String, Boolean> replays = new HashMap<>();
    boolean replayConflict;
    NoticeException.Code replayFailure;
    boolean removeOnReplayConflict;
    boolean removeAfterAttempt;

    @Override
    public Optional<StoredNotice> findByIdempotency(UUID institutionId, String idempotencyKey) {
        return notices.values().stream().filter(notice -> notice.institutionId().equals(institutionId)
                && notice.idempotencyKey().equals(idempotencyKey)).findFirst();
    }

    @Override
    public Optional<StoredNotice> findById(UUID institutionId, UUID noticeId) {
        return Optional.ofNullable(notices.get(noticeId)).filter(notice -> notice.institutionId().equals(institutionId));
    }

    @Override
    public boolean replayRecorded(UUID institutionId, UUID noticeId, String idempotencyKey) {
        return replays.containsKey(replayKey(institutionId, noticeId, idempotencyKey));
    }

    @Override
    public void recordReplay(UUID institutionId, UUID noticeId, String idempotencyKey) {
        if (replayFailure != null) {
            throw new NoticeException(replayFailure);
        }
        if (replayConflict) {
            if (removeOnReplayConflict) {
                notices.remove(noticeId);
            }
            throw new NoticeException(NoticeException.Code.IDEMPOTENCY_CONFLICT);
        }
        if (replays.putIfAbsent(replayKey(institutionId, noticeId, idempotencyKey), Boolean.TRUE) != null) {
            throw new NoticeException(NoticeException.Code.IDEMPOTENCY_CONFLICT);
        }
    }

    @Override
    public void insert(StoredNotice notice) {
        if (findByIdempotency(notice.institutionId(), notice.idempotencyKey()).isPresent()) {
            throw new NoticeException(NoticeException.Code.IDEMPOTENCY_CONFLICT);
        }
        notices.put(notice.noticeId(), notice);
    }

    @Override
    public void recordAttempt(UUID noticeId, UUID recipientId, DeliveryState state, int attempts,
                              String externalReference) {
        StoredNotice notice = notices.get(noticeId);
        List<StoredRecipient> recipients = notice.recipients().stream()
                .map(recipient -> recipient.recipientId().equals(recipientId)
                        ? new StoredRecipient(recipient.recipientId(), recipient.subjectReference(), recipient.channel(),
                        recipient.destination(), state, attempts, externalReference) : recipient).toList();
        notices.put(noticeId, new StoredNotice(notice.noticeId(), notice.institutionId(), notice.idempotencyKey(),
                notice.fingerprint(), notice.templateName(), notice.templateVersion(), notice.audience(), notice.subject(),
                notice.body(), notice.state(), notice.correlationId(), notice.traceparent(), notice.actorReference(),
                notice.createdAt(), recipients));
        if (removeAfterAttempt) {
            notices.remove(noticeId);
        }
    }

    @Override
    public void appendAudit(AuditEntry entry) {
        audits.add(entry);
    }

    @Override
    public String latestIntegrityHash(UUID institutionId) {
        return audits.stream().filter(entry -> entry.institutionId().equals(institutionId))
                .reduce((first, second) -> second).map(AuditEntry::integrityHash).orElse("");
    }

    @Override
    public List<AuditEntry> searchAudit(UUID institutionId, int limit, int offset) {
        return audits.stream().filter(entry -> entry.institutionId().equals(institutionId))
                .skip(offset).limit(limit).toList();
    }

    private static String replayKey(UUID institutionId, UUID noticeId, String idempotencyKey) {
        return institutionId + "|" + noticeId + "|" + idempotencyKey;
    }
}
