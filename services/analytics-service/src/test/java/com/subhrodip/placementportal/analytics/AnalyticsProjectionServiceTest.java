package com.subhrodip.placementportal.analytics;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnalyticsProjectionServiceTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void appliesKnownEventOnceAndQueriesFreshValue() {
        InMemoryStore store = new InMemoryStore();
        AnalyticsProjectionService service = new AnalyticsProjectionService(store,
                Clock.fixed(NOW, ZoneOffset.UTC));
        ProjectionEvent event = event("student.enrolled", Map.of());
        assertEquals("APPLIED", service.accept(event).outcome());
        assertEquals("DUPLICATE", service.accept(event).outcome());
        KpiSnapshot snapshot = service.query("enrolment-total", INSTITUTION,
                institutionScope(INSTITUTION));
        assertEquals(BigDecimal.ONE, snapshot.value());
        assertEquals("FRESH", snapshot.freshness());
    }

    @Test
    void queryMetricsKeepOnlyBoundedKpiAndFreshnessLabels() {
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        Metrics.addRegistry(registry);
        try {
            AnalyticsProjectionService service = new AnalyticsProjectionService(new InMemoryStore(),
                    Clock.fixed(NOW, ZoneOffset.UTC));
            service.query("enrolment-total", INSTITUTION, institutionScope(INSTITUTION));
            String scrape = registry.scrape();
            assertTrue(scrape.contains("analytics_kpi_queries_total"));
            assertTrue(scrape.contains("kpi=\"enrolment-total\""));
            assertTrue(scrape.contains("freshness=\"NEVER\""));
            assertTrue(!scrape.contains("institution_id") && !scrape.contains("actor_id")
                    && !scrape.contains("correlation_id") && !scrape.contains("email"));
        } finally {
            Metrics.removeRegistry(registry);
        }
    }

    @Test
    void rejectsUnknownPiiAndInvalidScope() {
        InMemoryStore store = new InMemoryStore();
        AnalyticsProjectionService service = new AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC));
        assertEquals("QUARANTINED", service.accept(event("unknown.event", Map.of())).outcome());
        assertThrows(AnalyticsException.class, () -> service.accept(event("student.enrolled", Map.of("email", "x"))));
        assertThrows(AnalyticsException.class, () -> service.query("enrolment-total", INSTITUTION,
                institutionScope(UUID.randomUUID())));
        assertThrows(AnalyticsException.class, () -> service.query("not-a-kpi", INSTITUTION,
                institutionScope(INSTITUTION)));
        assertThrows(AnalyticsException.class, () -> service.query("enrolment-total", null,
                institutionScope(INSTITUTION)));
        assertThrows(AnalyticsException.class, () -> service.query("enrolment-total", INSTITUTION, null));
    }

    @Test
    void recordsScopedRejectionsWithoutChangingKpis() {
        InMemoryStore store = new InMemoryStore();
        AnalyticsProjectionService service = new AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC));
        ProjectionEvent unknown = event("unknown.event", Map.of());
        assertEquals("QUARANTINED", service.accept(unknown, institutionScope(INSTITUTION)).outcome());
        assertThrows(AnalyticsException.class, () -> service.accept(event("student.enrolled",
                Map.of("email", "synthetic")), institutionScope(INSTITUTION)));
        assertThrows(AnalyticsException.class, () -> service.accept(eventWithInstitution(UUID.randomUUID()),
                institutionScope(INSTITUTION)));
        assertEquals(List.of("INGEST:QUARANTINED", "INGEST:INVALID", "INGEST:SCOPE_DENIED"), store.operations);
        assertEquals(BigDecimal.ZERO, service.query("enrolment-total", INSTITUTION,
                institutionScope(INSTITUTION)).value());
    }

    @Test
    void handlesPaymentAttendanceAndInvalidAmounts() {
        InMemoryStore store = new InMemoryStore();
        AnalyticsProjectionService service = new AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC));
        assertEquals("APPLIED", service.accept(event("finance.payment.updated",
                Map.of("status", "SUCCEEDED", "amount", "12.50"))).outcome());
        assertEquals("APPLIED", service.accept(event("attendance.marked", Map.of("shortage", true))).outcome());
        assertEquals("ACKNOWLEDGED", service.accept(event("finance.payment.updated",
                Map.of("status", "FAILED", "amount", "not-money"))).outcome());
        assertEquals("ACKNOWLEDGED", service.accept(event("attendance.marked", Map.of("shortage", false))).outcome());
    }

    @Test
    void rebuildsOnlyMatchingInstitutionAndMarksStale() {
        InMemoryStore store = new InMemoryStore();
        AnalyticsProjectionService service = new AnalyticsProjectionService(store,
                Clock.fixed(NOW.plusSeconds(301), ZoneOffset.UTC));
        ProjectionEvent event = event("student.enrolled", Map.of());
        service.rebuild(INSTITUTION, providerScope("audit"), List.of(event));
        assertEquals("STALE", service.query("enrolment-total", INSTITUTION,
                providerScope("audit")).freshness());
        assertThrows(AnalyticsException.class, () -> service.rebuild(INSTITUTION,
                institutionScope(INSTITUTION),
                List.of(event("student.enrolled", Map.of()), eventWithInstitution(UUID.randomUUID()))));
    }

    @Test
    void globalScopeRequiresRecentMfaAndReason() {
        AnalyticsScope denied = new AnalyticsScope("issuer", "provider", null, true, "", "source", "", Set.of("platform-super-admin"));
        AnalyticsScope allowed = providerScope("kpi export");
        assertTrue(!denied.permitsGlobal());
        assertTrue(allowed.permitsGlobal());
        assertTrue(!allowed.permits(null));
        assertTrue(!new AnalyticsScope("issuer", "operator", null, false, "MFA_RECENT", "source", "", Set.of()).permits(INSTITUTION));
        assertTrue(!new AnalyticsScope("issuer", "provider", null, true, "MFA_EXPIRED", "source", "audit", Set.of("platform-super-admin")).permits(INSTITUTION));
        assertTrue(!new AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", "source", " ", Set.of("platform-super-admin")).permits(INSTITUTION));
    }

    @Test
    void projectsEveryCatalogEventAndQuarantinesMalformedAmounts() {
        InMemoryStore store = new InMemoryStore();
        AnalyticsProjectionService service = new AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC));
        assertEquals("APPLIED", service.accept(event("student.application.submitted", Map.of())).outcome());
        assertEquals("APPLIED", service.accept(event("academics.registration.completed", Map.of())).outcome());
        assertEquals("APPLIED", service.accept(event("assessment.marks.completed", Map.of())).outcome());
        assertEquals("APPLIED", service.accept(event("assessment.result.published", Map.of())).outcome());
        assertEquals("APPLIED", service.accept(event("communication.notice.delivered", Map.of())).outcome());
        assertEquals("APPLIED", service.accept(event("privacy.request.completed", Map.of())).outcome());
        assertEquals("QUARANTINED", service.accept(event("finance.payment.updated",
                Map.of("status", "SUCCEEDED", "amount", "bad"))).outcome());
        assertEquals("QUARANTINED", service.accept(event("finance.payment.updated",
                Map.of("status", "SUCCEEDED", "amount", -1))).outcome());
        assertEquals("ACKNOWLEDGED", service.accept(event("finance.payment.updated",
                Map.of("status", "FAILED", "amount", "1"))).outcome());
        assertEquals("QUARANTINED", service.accept(event("finance.payment.updated",
                Map.of("status", "SUCCEEDED"))).outcome());
        assertEquals("APPLIED", service.accept(event("finance.payment.updated",
                Map.of("status", "SUCCEEDED", "amount", 2.5))).outcome());
        assertEquals("QUARANTINED", service.accept(event("finance.payment.updated",
                Map.of("status", "SUCCEEDED", "amount", Double.NaN))).outcome());
        assertEquals("QUARANTINED", service.accept(event("finance.payment.updated",
                Map.of("status", "SUCCEEDED", "amount", true))).outcome());
    }

    @Test
    void rejectsMalformedEventsAndNestedPii() {
        AnalyticsProjectionService service = new AnalyticsProjectionService(new InMemoryStore(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        assertThrows(AnalyticsException.class, () -> service.accept(null));
        assertThrows(AnalyticsException.class, () -> service.accept(new ProjectionEvent(null, "student.enrolled",
                INSTITUTION, NOW, UUID.randomUUID(), Map.of())));
        assertThrows(AnalyticsException.class, () -> service.accept(event("student.enrolled",
                Map.of("nested", Map.of("phoneNumber", "synthetic")))));
        assertThrows(AnalyticsException.class, () -> service.accept(event("student.enrolled",
                Map.of("items", List.of(Map.of("address", "synthetic"))))));
        Map<String, Object> safeNested = new HashMap<>();
        safeNested.put(null, List.of("synthetic"));
        assertEquals("APPLIED", service.accept(event("student.enrolled", safeNested)).outcome());
        assertThrows(AnalyticsException.class, () -> service.accept(new ProjectionEvent(UUID.randomUUID(), "",
                INSTITUTION, NOW, UUID.randomUUID(), Map.of())));
        assertThrows(AnalyticsException.class, () -> service.accept(new ProjectionEvent(UUID.randomUUID(),
                "student.enrolled", null, NOW, UUID.randomUUID(), Map.of())));
        assertThrows(AnalyticsException.class, () -> service.accept(new ProjectionEvent(UUID.randomUUID(),
                "student.enrolled", INSTITUTION, null, UUID.randomUUID(), Map.of())));
        assertThrows(AnalyticsException.class, () -> service.accept(new ProjectionEvent(UUID.randomUUID(),
                "student.enrolled", INSTITUTION, NOW, null, Map.of())));
        assertThrows(AnalyticsException.class, () -> service.accept(new ProjectionEvent(UUID.randomUUID(),
                "student.enrolled", INSTITUTION, NOW, UUID.randomUUID(), null)));
        assertThrows(AnalyticsException.class, () -> service.rebuild(INSTITUTION,
                institutionScope(INSTITUTION), null));
        assertThrows(AnalyticsException.class, () -> service.rebuild(INSTITUTION, null, List.of()));
        assertThrows(AnalyticsException.class, () -> service.rebuild(null,
                institutionScope(INSTITUTION), List.of()));
        assertThrows(AnalyticsException.class, () -> service.replay(event("student.enrolled", Map.of()),
                institutionScope(INSTITUTION)));
        assertThrows(AnalyticsException.class, () -> service.replay(event("student.enrolled", Map.of()), null));
        assertEquals("QUARANTINED", service.replay(event("unknown.event", Map.of()),
                providerScope("repair")).outcome());
        AnalyticsStore replayed = new InMemoryStore() {
            @Override
            public boolean claimReplay(ProjectionEvent event) {
                return false;
            }
        };
        assertEquals("DUPLICATE", new AnalyticsProjectionService(replayed, Clock.fixed(NOW, ZoneOffset.UTC))
                .replay(event("student.enrolled", Map.of()),
                        providerScope("repair")).outcome());
        new AnalyticsProjectionService(new JdbcAnalyticsStore(null));
    }

    @Test
    void preservesRetryabilityWhenProjectionEffectFails() {
        AnalyticsStore failing = new InMemoryStore() {
            @Override
            public void apply(UUID institutionId, String kpiId, BigDecimal delta, ProjectionEvent event) {
                throw new AnalyticsException("transient");
            }
        };
        AnalyticsProjectionService service = new AnalyticsProjectionService(failing, Clock.fixed(NOW, ZoneOffset.UTC));
        assertThrows(AnalyticsException.class, () -> service.accept(event("student.enrolled", Map.of())));
    }

    @Test
    void acknowledgesValidNoopsOnceAndRejectsBadRebuildBeforeMutation() {
        InMemoryStore store = new InMemoryStore();
        AnalyticsProjectionService service = new AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC));
        ProjectionEvent noop = event("attendance.marked", Map.of("shortage", false));
        assertEquals("ACKNOWLEDGED", service.accept(noop).outcome());
        assertEquals("DUPLICATE", service.accept(noop).outcome());
        assertEquals("ACKNOWLEDGED", service.replay(event("attendance.marked", Map.of("shortage", false)),
                providerScope("repair")).outcome());
        assertEquals("ACKNOWLEDGED", service.accept(event("finance.payment.updated", Map.of("status", "PENDING"))).outcome());
        assertEquals("QUARANTINED", service.accept(event("finance.payment.updated", Map.of())).outcome());
        ProjectionEvent applied = event("student.enrolled", Map.of());
        service.accept(applied);
        assertThrows(AnalyticsException.class, () -> service.rebuild(INSTITUTION, providerScope("repair"),
                List.of(applied, event("unknown.event", Map.of()))));
        assertEquals(BigDecimal.ONE, service.query("enrolment-total", INSTITUTION,
                institutionScope(INSTITUTION)).value());
        assertThrows(AnalyticsException.class, () -> service.rebuild(INSTITUTION, providerScope("repair"),
                List.of(applied, applied)));
    }

    @Test
    void auditsReplayAndFailedRebuildWithoutClearingValues() {
        List<String> operations = new ArrayList<>();
        InMemoryStore store = new InMemoryStore() {
            @Override
            public void operation(String operation, UUID institutionId, ProjectionEvent event,
                                  AnalyticsScope scope, String outcome) {
                operations.add(operation + ":" + outcome);
            }

            @Override
            public void rebuild(UUID institutionId, List<ProjectionEffect> effects) {
                throw new AnalyticsException("transient rebuild failure");
            }
        };
        AnalyticsProjectionService service = new AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC));
        ProjectionEvent enrolled = event("student.enrolled", Map.of());
        service.accept(enrolled);
        assertThrows(AnalyticsException.class, () -> service.rebuild(INSTITUTION, providerScope("repair"), List.of(enrolled)));
        assertEquals(BigDecimal.ONE, service.query("enrolment-total", INSTITUTION,
                institutionScope(INSTITUTION)).value());
        assertEquals("DUPLICATE", service.replay(enrolled, providerScope("repair")).outcome());
        assertEquals(List.of("REBUILD:RUNNING", "REBUILD:FAILED", "REPLAY:STARTED", "REPLAY:DUPLICATE"), operations);
    }

    @Test
    void auditsEveryReplayOutcomeAndFailsClosedWhenAuditIsUnavailable() {
        List<String> operations = new ArrayList<>();
        InMemoryStore store = new InMemoryStore() {
            @Override
            public void operation(String operation, UUID institutionId, ProjectionEvent event,
                                  AnalyticsScope scope, String outcome) {
                operations.add(outcome);
            }
        };
        AnalyticsProjectionService service = new AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC));
        assertEquals("ACKNOWLEDGED", service.replay(event("attendance.marked", Map.of("shortage", false)),
                providerScope("repair")).outcome());
        assertEquals("QUARANTINED", service.replay(event("unknown.event", Map.of()),
                providerScope("repair")).outcome());
        assertEquals(List.of("STARTED", "ACKNOWLEDGED", "STARTED", "QUARANTINED"), operations);

        InMemoryStore unavailable = new InMemoryStore() {
            @Override
            public void operation(String operation, UUID institutionId, ProjectionEvent event,
                                  AnalyticsScope scope, String outcome) {
                throw new AnalyticsException("audit unavailable");
            }
        };
        AnalyticsProjectionService blocked = new AnalyticsProjectionService(unavailable, Clock.fixed(NOW, ZoneOffset.UTC));
        ProjectionEvent enrolled = event("student.enrolled", Map.of());
        assertThrows(AnalyticsException.class, () -> blocked.replay(enrolled, providerScope("repair")));
        assertEquals(BigDecimal.ZERO, blocked.query("enrolment-total", INSTITUTION,
                institutionScope(INSTITUTION)).value());
        assertEquals("APPLIED", blocked.accept(enrolled).outcome());
    }

    @Test
    void rejectsIncompleteProviderIdentityAndAuthority() {
        List<AnalyticsScope> denied = List.of(
                new AnalyticsScope(null, INSTITUTION, true, "MFA_RECENT", "repair"),
                new AnalyticsScope("issuer", null, null, true, "MFA_RECENT", "source", "repair", Set.of("platform-super-admin")),
                new AnalyticsScope("issuer", " ", null, true, "MFA_RECENT", "source", "repair", Set.of("platform-super-admin")),
                new AnalyticsScope(null, "provider", null, true, "MFA_RECENT", "source", "repair", Set.of("platform-super-admin")),
                new AnalyticsScope(" ", "provider", null, true, "MFA_RECENT", "source", "repair", Set.of("platform-super-admin")),
                new AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", null, "repair", Set.of("platform-super-admin")),
                new AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", " ", "repair", Set.of("platform-super-admin")),
                new AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", "source", "repair", null),
                new AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", "source", "repair", Set.of("institution-operator")),
                new AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", "source", null, Set.of("platform-super-admin")));
        for (AnalyticsScope scope : denied) {
            assertTrue(!scope.permitsGlobal());
            assertTrue(!scope.permits(INSTITUTION));
        }
        assertTrue(new AnalyticsScope("issuer", "provider", null, true, "MFA_RECENT", "source", "repair",
                Set.of("provider-super-admin")).permitsGlobal());
        assertTrue(!institutionScope(INSTITUTION).permitsGlobal());
    }

    private static ProjectionEvent event(String type, Map<String, Object> data) {
        return new ProjectionEvent(UUID.randomUUID(), type, INSTITUTION, NOW,
                UUID.randomUUID(), data);
    }

    private static AnalyticsScope institutionScope(UUID institution) {
        return new AnalyticsScope("synthetic-issuer", "operator", institution, false,
                "MFA_RECENT", "synthetic-test-only", "routine", Set.of("institution-operator"));
    }

    private static AnalyticsScope providerScope(String reason) {
        return new AnalyticsScope("synthetic-issuer", "provider", null, true,
                "MFA_RECENT", "synthetic-test-only", reason, Set.of("platform-super-admin"));
    }

    private static ProjectionEvent eventWithInstitution(UUID institution) {
        return new ProjectionEvent(UUID.randomUUID(), "student.enrolled", institution, NOW,
                UUID.randomUUID(), Map.of());
    }

    private static class InMemoryStore implements AnalyticsStore {
        private final List<ProjectionEvent> claimed = new ArrayList<>();
        private final Map<String, KpiSnapshot> values = new HashMap<>();
        private final List<String> quarantined = new ArrayList<>();
        private final List<String> operations = new ArrayList<>();

        @Override
        public boolean claim(ProjectionEvent event) {
            return claimed.stream().noneMatch(previous -> previous.eventId().equals(event.eventId()))
                    && claimed.add(event);
        }

        @Override
        public void apply(UUID institutionId, String kpiId, BigDecimal delta, ProjectionEvent event) {
            String key = institutionId + ":" + kpiId;
            KpiSnapshot old = values.get(key);
            BigDecimal next = old == null ? delta : old.value().add(delta);
            values.put(key, new KpiSnapshot(kpiId, institutionId, next, event.occurredAt(), "FRESH", event.eventId()));
        }

        @Override
        public KpiSnapshot read(UUID institutionId, String kpiId, Instant now) {
            KpiSnapshot old = values.get(institutionId + ":" + kpiId);
            return old == null ? new KpiSnapshot(kpiId, institutionId, BigDecimal.ZERO, null, "NEVER", null)
                    : new KpiSnapshot(old.kpiId(), old.institutionId(), old.value(), old.lastEventAt(),
                    AnalyticsProjectionService.freshness(old.lastEventAt(), now), old.lastEventId());
        }

        @Override
        public void quarantine(ProjectionEvent event, String reason) {
            quarantined.add(reason);
        }

        @Override
        public void acknowledge(ProjectionEvent event) {
        }

        @Override
        public void operation(String operation, UUID institutionId, ProjectionEvent event,
                              AnalyticsScope scope, String outcome) {
            operations.add(operation + ":" + outcome);
        }

        @Override
        public void rebuild(UUID institutionId, List<ProjectionEffect> effects) {
            clear(institutionId);
            for (ProjectionEffect effect : effects) {
                claim(effect.event());
                if (effect.kpiId() != null) {
                    apply(institutionId, effect.kpiId(), effect.value(), effect.event());
                }
            }
        }

        @Override
        public void clear(UUID institutionId) {
            values.keySet().removeIf(key -> key.startsWith(institutionId + ":"));
            claimed.removeIf(event -> institutionId.equals(event.institutionId()));
        }
    }
}
