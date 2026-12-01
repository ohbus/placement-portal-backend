package com.subhrodip.placementportal.analytics;

import io.micronaut.core.annotation.Introspected;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Introspected
public record ProjectionEvent(
        UUID eventId,
        String type,
        UUID institutionId,
        Instant occurredAt,
        UUID correlationId,
        Map<String, Object> data) {
}
