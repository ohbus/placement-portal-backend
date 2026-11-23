package com.subhrodip.placementportal.runtime;

import java.time.Instant;
import java.util.Map;

public record IdempotencyRecord(String key, String intentHash, Map<String, Object> originalResult, Instant createdAt) {
    public IdempotencyRecord {
        if (key == null || key.length() < 8 || key.length() > 128 || intentHash == null || !intentHash.matches("[a-f0-9]{64}")
                || originalResult == null || createdAt == null) {
            throw new IllegalArgumentException("idempotency metadata is invalid");
        }
        originalResult = Map.copyOf(originalResult);
    }
}
