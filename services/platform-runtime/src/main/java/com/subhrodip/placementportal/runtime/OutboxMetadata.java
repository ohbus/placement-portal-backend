package com.subhrodip.placementportal.runtime;

import java.time.Instant;
import java.util.UUID;

public record OutboxMetadata(UUID eventId, String topic, int attempts, Instant availableAt, CorrelationContext correlation) {
    public OutboxMetadata {
        if (eventId == null || topic == null || topic.isBlank() || attempts < 0 || availableAt == null || correlation == null) {
            throw new IllegalArgumentException("outbox metadata is invalid");
        }
    }
}
