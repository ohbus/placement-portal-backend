package com.subhrodip.placementportal.communication;

import java.time.Instant;
import java.util.UUID;

public record NoticeView(
        UUID noticeId,
        UUID institutionId,
        String templateName,
        int templateVersion,
        NoticeState state,
        int recipientCount,
        int sentCount,
        int failedCount,
        int dlqCount,
        UUID correlationId,
        Instant createdAt) {
}
