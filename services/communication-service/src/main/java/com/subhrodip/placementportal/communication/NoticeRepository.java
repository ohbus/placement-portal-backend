package com.subhrodip.placementportal.communication;

import java.util.Optional;
import java.util.UUID;

public interface NoticeRepository {
    Optional<StoredNotice> findByIdempotency(UUID institutionId, String idempotencyKey);

    Optional<StoredNotice> findById(UUID institutionId, UUID noticeId);

    void insert(StoredNotice notice);

    void recordAttempt(UUID noticeId, UUID recipientId, DeliveryState state, int attempts,
                       String externalReference);

    void appendAudit(AuditEntry entry);

    String latestIntegrityHash(UUID institutionId);
}
