package com.subhrodip.placementportal.runtime;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record CloudEventEnvelope(
        UUID id,
        String type,
        String source,
        Instant time,
        String subject,
        String schemaVersion,
        UUID aggregateId,
        UUID institutionId,
        String actorId,
        UUID correlationId,
        UUID causationId,
        Map<String, Object> data) {
    public CloudEventEnvelope {
        if (id == null || type == null || type.isBlank() || source == null || source.isBlank()
                || time == null || subject == null || subject.isBlank() || !schemaVersion.matches("v[0-9]+")
                || aggregateId == null || institutionId == null || actorId == null || actorId.isBlank()
                || correlationId == null || causationId == null || data == null) {
            throw new IllegalArgumentException("event envelope is incomplete");
        }
        data = Map.copyOf(data);
    }
}
