package com.subhrodip.placementportal.analytics;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.List;

public interface AnalyticsStore {
    boolean claim(ProjectionEvent event);

    default boolean claimReplay(ProjectionEvent event) {
        return claim(event);
    }

    void apply(UUID institutionId, String kpiId, BigDecimal delta, ProjectionEvent event);

    KpiSnapshot read(UUID institutionId, String kpiId, Instant now);

    void quarantine(ProjectionEvent event, String reason);

    default void quarantineAndAudit(ProjectionEvent event, String reason, AnalyticsScope scope) {
        quarantine(event, reason);
        if (scope != null) {
            operation("INGEST", event.institutionId(), event, scope, "QUARANTINED");
        }
    }

    void clear(UUID institutionId);

    default void acknowledge(ProjectionEvent event) {
        throw new AnalyticsException("event acknowledgement unavailable");
    }

    default void rebuild(UUID institutionId, List<ProjectionEffect> effects) {
        throw new AnalyticsException("atomic rebuild unavailable");
    }

    default void operation(String operation, UUID institutionId, ProjectionEvent event,
                           AnalyticsScope scope, String outcome) {
        throw new AnalyticsException("operation audit unavailable");
    }

    record ProjectionEffect(ProjectionEvent event, String kpiId, BigDecimal value) {
    }
}
