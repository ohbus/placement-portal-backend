package com.subhrodip.placementportal.analytics;

import io.micronaut.http.HttpResponse;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AnalyticsControllerTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void enforcesInstitutionScopeForIngestAndReads() {
        TestStore store = new TestStore();
        AnalyticsController controller = new AnalyticsController(new AnalyticsProjectionService(store,
                Clock.fixed(NOW, ZoneOffset.UTC)), "synthetic-issuer", "erp-api", "synthetic-test-only");
        Authentication authentication = Authentication.build("operator", List.of("institution-operator"),
                Map.of("aud", "erp-api", "iss", "synthetic-issuer", "institution_id", INSTITUTION.toString(),
                        "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", "synthetic-test-only"));
        ProjectionEvent event = new ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION,
                NOW, UUID.randomUUID(), Map.of());
        HttpResponse<AnalyticsProjectionService.ProjectionResult> response = controller.ingest(event,
                authentication, null);
        assertEquals("APPLIED", response.body().outcome());
        assertEquals(1, controller.query("enrolment-total", INSTITUTION, authentication, null).value().intValue());
        assertThrows(AnalyticsException.class, () -> controller.ingest(
                new ProjectionEvent(UUID.randomUUID(), "student.enrolled", UUID.randomUUID(), NOW,
                        UUID.randomUUID(), Map.of()), authentication, null));
    }

    @Test
    void providerControlsRebuildAndReplayNeedMfaAndReason() {
        TestStore store = new TestStore();
        AnalyticsController controller = new AnalyticsController(new AnalyticsProjectionService(store,
                Clock.fixed(NOW, ZoneOffset.UTC)), "synthetic-issuer", "erp-api", "synthetic-test-only");
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("aud", "erp-api", "iss", "synthetic-issuer", "global_provider", true,
                        "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", "synthetic-test-only"));
        ProjectionEvent event = new ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION,
                NOW, UUID.randomUUID(), Map.of());
        assertThrows(AnalyticsException.class, () -> controller.rebuild(
                new AnalyticsController.RebuildCommand(INSTITUTION, List.of(event)), provider, null));
        assertEquals("REBUILT", controller.rebuild(new AnalyticsController.RebuildCommand(INSTITUTION,
                List.of(event)), provider, "incident-42").body().get("status"));
        assertEquals("APPLIED", controller.replay(eventWithNewId(), provider, "incident-42")
                .body().outcome());
        assertEquals(List.of("REBUILD:RUNNING", "REBUILD:SUCCEEDED", "REPLAY:STARTED", "REPLAY:APPLIED"),
                store.operations);
        assertEquals(2, controller.query("enrolment-total", INSTITUTION, provider, "incident-42")
                .value().intValue());
    }

    @Test
    void rejectsMissingOrMalformedAuthentication() {
        TestStore store = new TestStore();
        AnalyticsController controller = new AnalyticsController(new AnalyticsProjectionService(store,
                Clock.fixed(NOW, ZoneOffset.UTC)), "synthetic-issuer", "erp-api", "synthetic-test-only");
        ProjectionEvent event = new ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION,
                NOW, UUID.randomUUID(), Map.of());
        assertThrows(AnalyticsException.class, () -> controller.ingest(event, null, null));
        Authentication malformed = Authentication.build("operator", Map.of("institution_id", "bad"));
        assertThrows(AnalyticsException.class, () -> controller.ingest(event, malformed, null));
        Authentication noScope = Authentication.build("operator", Map.of());
        assertThrows(AnalyticsException.class, () -> controller.ingest(event, noScope, null));
        Authentication blankSubject = Authentication.build("", Map.of("institution_id", INSTITUTION.toString()));
        assertThrows(AnalyticsException.class, () -> controller.ingest(event, blankSubject, null));
    }

    @Test
    void acceptsUuidClaimAndDeniesGlobalQueryWithoutMfaReason() {
        TestStore store = new TestStore();
        AnalyticsController controller = new AnalyticsController(new AnalyticsProjectionService(store,
                Clock.fixed(NOW, ZoneOffset.UTC)), "synthetic-issuer", "erp-api", "synthetic-test-only");
        Authentication authentication = Authentication.build("operator", List.of("institution-operator"),
                Map.of("aud", "erp-api", "iss", "synthetic-issuer", "institution_id", INSTITUTION,
                        "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", "synthetic-test-only"));
        ProjectionEvent event = new ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION,
                NOW, UUID.randomUUID(), Map.of());
        assertEquals("APPLIED", controller.ingest(event, authentication, "routine").body().outcome());
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("aud", "erp-api", "iss", "synthetic-issuer", "global_provider", true,
                        "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", "synthetic-test-only"));
        assertThrows(AnalyticsException.class, () -> controller.query("enrolment-total", INSTITUTION,
                provider, null));
    }

    @Test
    void rejectsUntrustedClaimsAndBooleanProviderEscalation() {
        AnalyticsController controller = new AnalyticsController(new AnalyticsProjectionService(new TestStore(),
                Clock.fixed(NOW, ZoneOffset.UTC)), "synthetic-issuer", "erp-api", "synthetic-test-only");
        Map<String, Object> valid = Map.of("iss", "synthetic-issuer", "aud", List.of("erp-api"),
                "institution_id", INSTITUTION, "mfa_assurance", "MFA_RECENT",
                "mfa_assurance_source", "synthetic-test-only");
        for (String claim : List.of("iss", "aud", "mfa_assurance", "mfa_assurance_source")) {
            Map<String, Object> invalid = new HashMap<>(valid);
            invalid.put(claim, "untrusted");
            Authentication authentication = Authentication.build("operator", List.of("institution-operator"), invalid);
            assertThrows(AnalyticsException.class, () -> controller.ingest(eventWithNewId(), authentication, null));
            invalid.remove(claim);
            Authentication missing = Authentication.build("operator", List.of("institution-operator"), invalid);
            assertThrows(AnalyticsException.class, () -> controller.ingest(eventWithNewId(), missing, null));
        }
        Map<String, Object> booleanProvider = new HashMap<>(valid);
        booleanProvider.put("global_provider", true);
        Authentication operator = Authentication.build("operator", List.of("institution-operator"), booleanProvider);
        assertThrows(AnalyticsException.class, () -> controller.replay(eventWithNewId(), operator, "incident"));
        Authentication provider = Authentication.build("provider", List.of("provider-super-admin"), valid);
        assertEquals("APPLIED", controller.replay(eventWithNewId(), provider, "incident").body().outcome());
        AnalyticsController unconfigured = new AnalyticsController(new AnalyticsProjectionService(new TestStore(),
                Clock.fixed(NOW, ZoneOffset.UTC)), "", "", "");
        assertThrows(AnalyticsException.class, () -> unconfigured.ingest(eventWithNewId(), provider, "incident"));
    }

    private static ProjectionEvent eventWithNewId() {
        return new ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION, NOW,
                UUID.randomUUID(), Map.of());
    }

    private static final class TestStore implements AnalyticsStore {
        private final List<ProjectionEvent> claimed = new ArrayList<>();
        private final Map<String, KpiSnapshot> values = new HashMap<>();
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
            BigDecimal value = old == null ? delta : old.value().add(delta);
            values.put(key, new KpiSnapshot(kpiId, institutionId, value, event.occurredAt(), "FRESH", event.eventId()));
        }

        @Override
        public KpiSnapshot read(UUID institutionId, String kpiId, Instant now) {
            KpiSnapshot result = values.get(institutionId + ":" + kpiId);
            return result == null ? new KpiSnapshot(kpiId, institutionId, BigDecimal.ZERO, null,
                    "NEVER", null) : result;
        }

        @Override
        public void quarantine(ProjectionEvent event, String reason) {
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
