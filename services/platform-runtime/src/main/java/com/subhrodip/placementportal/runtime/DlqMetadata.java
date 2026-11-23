package com.subhrodip.placementportal.runtime;

import java.time.Instant;
import java.util.UUID;

public record DlqMetadata(UUID eventId, String originalTopic, int partition, long offset, int attempts,
                          Instant failedAt, String errorCode, CorrelationContext correlation) {
    public DlqMetadata {
        if (eventId == null || originalTopic == null || originalTopic.isBlank() || partition < 0 || offset < 0
                || attempts < 1 || failedAt == null || errorCode == null || errorCode.isBlank() || correlation == null) {
            throw new IllegalArgumentException("DLQ metadata is invalid");
        }
    }
}
