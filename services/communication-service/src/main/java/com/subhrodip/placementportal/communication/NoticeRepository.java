package com.subhrodip.placementportal.communication;

import java.util.Optional;
import java.util.List;
import java.util.UUID;

public interface NoticeRepository {
    Optional<StoredNotice> findByIdempotency(UUID institutionId, String idempotencyKey);

    Optional<StoredNotice> findById(UUID institutionId, UUID noticeId);

    boolean replayRecorded(UUID institutionId, UUID noticeId, String idempotencyKey);

    void recordReplay(UUID institutionId, UUID noticeId, String idempotencyKey);

    void insert(StoredNotice notice);

    void recordAttempt(UUID noticeId, UUID recipientId, DeliveryState state, int attempts,
                       String externalReference);

    void appendAudit(AuditEntry entry);

    String latestIntegrityHash(UUID institutionId);

    default List<AuditEntry> searchAudit(UUID institutionId, int limit, int offset) {
        throw new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE);
    }
}
