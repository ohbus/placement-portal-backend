package com.subhrodip.placementportal.runtime;

import java.util.UUID;

public record CorrelationContext(UUID correlationId, String traceparent, UUID institutionId, String actorId) {
    public CorrelationContext {
        if (correlationId == null || traceparent == null || traceparent.isBlank()) {
            throw new IllegalArgumentException("correlation context is incomplete");
        }
    }
}
