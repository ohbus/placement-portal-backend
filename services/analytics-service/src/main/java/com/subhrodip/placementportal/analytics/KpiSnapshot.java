package com.subhrodip.placementportal.analytics;

import io.micronaut.core.annotation.Introspected;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Introspected
public record KpiSnapshot(
        String kpiId,
        UUID institutionId,
        BigDecimal value,
        Instant lastEventAt,
        String freshness,
        UUID lastEventId,
        Long lagSeconds,
        String rebuildState) {
    public KpiSnapshot(String kpiId, UUID institutionId, BigDecimal value, Instant lastEventAt,
                       String freshness, UUID lastEventId) {
        this(kpiId, institutionId, value, lastEventAt, freshness, lastEventId, null, "IDLE");
    }
}
