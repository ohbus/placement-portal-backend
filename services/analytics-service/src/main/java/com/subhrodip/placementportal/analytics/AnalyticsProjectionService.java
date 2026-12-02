package com.subhrodip.placementportal.analytics;

import jakarta.inject.Singleton;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.ArrayList;
import java.util.HashSet;
import io.micrometer.core.instrument.Metrics;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Singleton
public final class AnalyticsProjectionService {
    private static final Set<String> KPI_IDS = Set.of(
            "application-conversion", "enrolment-total", "registration-completion",
            "attendance-shortage", "fees-demanded-collected-outstanding", "marks-completion",
            "results-published", "notices-delivered", "privacy-requests-completed");
    private static final Set<String> PII_KEYS = Set.of(
            "email", "phone", "name", "address", "document", "raw", "token", "secret", "sql");
    private final AnalyticsStore store;
    private final Clock clock;

    public AnalyticsProjectionService(JdbcAnalyticsStore store) {
        this(store, Clock.systemUTC());
    }

    AnalyticsProjectionService(AnalyticsStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    public ProjectionResult accept(ProjectionEvent event) {
        return accept(event, null);
    }

    /**
     * Consumes an event after the caller's institution scope has been checked.
     * The no-scope overload is retained for trusted in-process consumers only.
     */
    public ProjectionResult accept(ProjectionEvent event, AnalyticsScope scope) {
        try {
            validateEvent(event);
        } catch (AnalyticsException exception) {
            Metrics.counter("analytics.events", "outcome", "INVALID").increment();
            auditRejected(event, scope, "INVALID");
            throw exception;
        }
        if (scope != null && !scope.permits(event.institutionId())) {
            Metrics.counter("analytics.events", "outcome", "SCOPE_DENIED").increment();
            auditRejected(event, scope, "SCOPE_DENIED");
            throw new AnalyticsException("event institution scope denied");
        }
        if (!store.claim(event)) {
            Metrics.counter("analytics.events", "outcome", "DUPLICATE").increment();
            return new ProjectionResult(false, "DUPLICATE", null);
        }
        KpiDelta delta = delta(event);
        if (delta == null && isNoop(event)) {
            store.acknowledge(event);
            return new ProjectionResult(false, "ACKNOWLEDGED", null);
        }
        if (delta == null) {
            store.quarantineAndAudit(event, "UNKNOWN_EVENT_TYPE", scope);
            Metrics.counter("analytics.events", "outcome", "QUARANTINED").increment();
            return new ProjectionResult(false, "QUARANTINED", null);
        }
        store.apply(event.institutionId(), delta.kpiId(), delta.value(), event);
        return new ProjectionResult(true, "APPLIED", delta.kpiId());
    }

    private void auditRejected(ProjectionEvent event, AnalyticsScope scope, String outcome) {
        if (event != null && event.institutionId() != null && scope != null) {
            recordOperation("INGEST", event.institutionId(), event, scope, outcome);
        }
    }

    public KpiSnapshot query(String kpiId, UUID institutionId, AnalyticsScope scope) {
        requireKpi(kpiId);
        if (institutionId == null || scope == null || !scope.permits(institutionId)) {
            throw new AnalyticsException("institution scope denied");
        }
        KpiSnapshot snapshot = store.read(institutionId, kpiId, clock.instant());
        Metrics.counter("analytics.kpi.queries", "kpi", kpiId, "freshness", snapshot.freshness()).increment();
        return snapshot;
    }

    public void rebuild(UUID institutionId, AnalyticsScope scope, List<ProjectionEvent> history) {
        if (institutionId == null || scope == null || !scope.permits(institutionId)) {
            throw new AnalyticsException("institution scope denied");
        }
        if (history == null) {
            throw new AnalyticsException("event history is required");
        }
        List<AnalyticsStore.ProjectionEffect> effects = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        for (ProjectionEvent event : history) {
            validateEvent(event);
            if (!institutionId.equals(event.institutionId())) {
                throw new AnalyticsException("event institution mismatch");
            }
            if (!seen.add(event.eventId())) {
                throw new AnalyticsException("duplicate rebuild event");
            }
            KpiDelta delta = delta(event);
            if (delta == null && !isNoop(event)) {
                throw new AnalyticsException("invalid rebuild event");
            }
            effects.add(new AnalyticsStore.ProjectionEffect(event,
                    delta == null ? null : delta.kpiId(), delta == null ? null : delta.value()));
        }
        recordOperation("REBUILD", institutionId, null, scope, "RUNNING");
        try {
            store.rebuild(institutionId, effects);
        } catch (RuntimeException exception) {
            recordOperation("REBUILD", institutionId, null, scope, "FAILED");
            throw exception;
        }
        recordOperation("REBUILD", institutionId, null, scope, "SUCCEEDED");
    }

    public ProjectionResult replay(ProjectionEvent event, AnalyticsScope scope) {
        if (scope == null || !scope.permitsGlobal()) {
            throw new AnalyticsException("provider MFA and access reason required for replay");
        }
        validateEvent(event);
        recordOperation("REPLAY", event.institutionId(), event, scope, "STARTED");
        ProjectionResult result;
        try {
            if (!store.claimReplay(event)) {
                result = new ProjectionResult(false, "DUPLICATE", null);
            } else {
                KpiDelta delta = delta(event);
                if (delta == null && isNoop(event)) {
                    store.acknowledge(event);
                    result = new ProjectionResult(false, "ACKNOWLEDGED", null);
                } else if (delta == null) {
                    store.quarantine(event, "UNKNOWN_EVENT_TYPE");
                    result = new ProjectionResult(false, "QUARANTINED", null);
                } else {
                    store.apply(event.institutionId(), delta.kpiId(), delta.value(), event);
                    result = new ProjectionResult(true, "APPLIED", delta.kpiId());
                }
            }
        } catch (RuntimeException exception) {
            recordOperation("REPLAY", event.institutionId(), event, scope, "FAILED");
            throw exception;
        }
        recordOperation("REPLAY", event.institutionId(), event, scope, result.outcome());
        return result;
    }

    private void recordOperation(String operation, UUID institutionId, ProjectionEvent event,
                                 AnalyticsScope scope, String outcome) {
        store.operation(operation, institutionId, event, scope, outcome);
        Metrics.counter("analytics.operations", "operation", operation, "outcome", outcome).increment();
    }

    private static boolean isNoop(ProjectionEvent event) {
        return ("attendance.marked".equals(event.type()) && Boolean.FALSE.equals(event.data().get("shortage")))
                || ("finance.payment.updated".equals(event.type())
                && Set.of("PENDING", "FAILED", "CANCELLED").contains(String.valueOf(event.data().get("status"))));
    }

    static String freshness(Instant lastEventAt, Instant now) {
        if (lastEventAt == null) {
            return "NEVER";
        }
        return Duration.between(lastEventAt, now).getSeconds() > 300 ? "STALE" : "FRESH";
    }

    private static void validateEvent(ProjectionEvent event) {
        if (event == null || event.eventId() == null || event.type() == null || event.type().isBlank()
                || event.institutionId() == null || event.occurredAt() == null || event.correlationId() == null) {
            throw new AnalyticsException("event identity and scope are required");
        }
        if (event.data() == null || containsPii(event.data())) {
            throw new AnalyticsException("event payload is not privacy safe");
        }
    }

    private static boolean containsPii(Map<String, Object> values) {
        return containsPiiMap(values);
    }

    private static boolean containsPiiMap(Map<?, ?> values) {
        for (Map.Entry<?, ?> entry : values.entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().toString().toLowerCase(Locale.ROOT);
            for (String piiKey : PII_KEYS) {
                if (key.contains(piiKey)) {
                    return true;
                }
            }
            if (entry.getValue() instanceof Map<?, ?> nested && containsPiiMap(nested)) {
                return true;
            }
            if (entry.getValue() instanceof Iterable<?> valuesList) {
                for (Object value : valuesList) {
                    if (value instanceof Map<?, ?> nested && containsPiiMap(nested)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void requireKpi(String kpiId) {
        if (kpiId == null || !KPI_IDS.contains(kpiId)) {
            throw new AnalyticsException("unsupported KPI");
        }
    }

    private static KpiDelta delta(ProjectionEvent event) {
        return switch (event.type()) {
            case "student.application.submitted" -> new KpiDelta("application-conversion", BigDecimal.ONE);
            case "student.enrolled" -> new KpiDelta("enrolment-total", BigDecimal.ONE);
            case "academics.registration.completed" -> new KpiDelta("registration-completion", BigDecimal.ONE);
            case "attendance.marked" -> Boolean.TRUE.equals(event.data().get("shortage"))
                    ? new KpiDelta("attendance-shortage", BigDecimal.ONE) : null;
            case "finance.payment.updated" -> "SUCCEEDED".equals(event.data().get("status"))
                    ? amountDelta(event.data().get("amount")) : null;
            case "assessment.marks.completed" -> new KpiDelta("marks-completion", BigDecimal.ONE);
            case "assessment.result.published" -> new KpiDelta("results-published", BigDecimal.ONE);
            case "communication.notice.delivered" -> new KpiDelta("notices-delivered", BigDecimal.ONE);
            case "privacy.request.completed" -> new KpiDelta("privacy-requests-completed", BigDecimal.ONE);
            default -> null;
        };
    }

    private static KpiDelta amountDelta(Object raw) {
        BigDecimal value = amount(raw);
        return value == null ? null : new KpiDelta("fees-demanded-collected-outstanding", value);
    }

    private static BigDecimal amount(Object raw) {
        if (raw instanceof Number number) {
            try {
                BigDecimal value = new BigDecimal(number.toString());
                return value.signum() > 0 ? value : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        if (raw instanceof String text) {
            try {
                BigDecimal value = new BigDecimal(text);
                return value.signum() > 0 ? value : null;
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    public record ProjectionResult(boolean applied, String outcome, String kpiId) {
    }

    private record KpiDelta(String kpiId, BigDecimal value) {
    }
}
