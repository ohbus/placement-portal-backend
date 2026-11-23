package com.subhrodip.placementportal.runtime;

import java.time.Instant;
import java.util.UUID;

public record InboxMetadata(UUID eventId, String consumer, Instant processedAt) {
    public InboxMetadata {
        if (eventId == null || consumer == null || consumer.isBlank() || processedAt == null) {
            throw new IllegalArgumentException("inbox metadata is invalid");
        }
    }
}
