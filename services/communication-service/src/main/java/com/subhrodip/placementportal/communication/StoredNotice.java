package com.subhrodip.placementportal.communication;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record StoredNotice(
        UUID noticeId,
        UUID institutionId,
        String idempotencyKey,
        String fingerprint,
        String templateName,
        int templateVersion,
        String audience,
        String subject,
        String body,
        NoticeState state,
        UUID correlationId,
        String actorReference,
        Instant createdAt,
        List<StoredRecipient> recipients) {
    public StoredNotice {
        recipients = List.copyOf(recipients);
    }
}
