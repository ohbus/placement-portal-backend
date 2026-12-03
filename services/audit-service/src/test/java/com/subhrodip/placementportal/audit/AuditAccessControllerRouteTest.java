package com.subhrodip.placementportal.audit;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Get;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class AuditAccessControllerRouteTest {
    @Test
    void declaresBoundedAuditSearchRoute() throws Exception {
        Method method = AuditAccessController.class.getDeclaredMethod("search", String.class, String.class, UUID.class,
                String.class, Instant.class, Instant.class, Integer.class,
                String.class, Authentication.class);
        assertEquals("/events", method.getAnnotation(Get.class).value());
        Method export = AuditAccessController.class.getDeclaredMethod("export", String.class, String.class, UUID.class,
                String.class, Instant.class, Instant.class, Integer.class,
                String.class, String.class, Authentication.class);
        assertEquals("/events/export", export.getAnnotation(Get.class).value());
        Method admin = AuditAccessController.class.getDeclaredMethod("adminSearch", String.class, UUID.class,
                String.class, String.class, UUID.class, String.class, Instant.class, Instant.class, Integer.class,
                UUID.class, String.class, String.class, Authentication.class);
        assertEquals("/admin/events", admin.getAnnotation(Get.class).value());
    }

    @Test
    void adminSearchEnforcesProviderScopeAndReturnsEvents() {
        UUID institution = UUID.randomUUID();
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "MFA_RECENT"));
        Authentication operator = Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", institution.toString(), "mfa_assurance", "MFA_RECENT"));
        AuditIngestionService.AuditEvent event = new AuditIngestionService.AuditEvent(UUID.randomUUID(),
                "actor-hash", institution, "registration", UUID.randomUUID(), "SUCCESS", Instant.now(),
                UUID.randomUUID(), null, "standard");
        AuditAccessController controller = new AuditAccessController(new StubAuditService(List.of(event), null));
        assertEquals(HttpStatus.OK, controller.adminSearch("GLOBAL_PROVIDER", null, null, null, null, null,
                null, null, 50, null, null, "provider review", provider).getStatus());
        assertEquals(HttpStatus.OK, controller.adminSearch("INSTITUTION", institution, null, null, null, null,
                null, null, 50, null, null, "institution review", operator).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.adminSearch("GLOBAL_PROVIDER", null, null, null, null, null,
                null, null, 50, null, null, "provider review", operator).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.adminSearch("INSTITUTION", UUID.randomUUID(), null, null,
                null, null, null, null, 50, null, null, "institution review", operator).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.adminSearch("INSTITUTION", institution, null, null, null,
                null, null, null, 50, null, null, "", operator).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, controller.adminSearch("GLOBAL_PROVIDER", null, null, null, null,
                null, null, null, 101, null, null, "provider review", provider).getStatus());
        assertEquals(HttpStatus.OK, controller.adminSearchFiltered("GLOBAL_PROVIDER", null, "registration",
                "actor-hash", event.targetId(), "SUCCESS", null, null, 1, event.correlationId(),
                AuditIngestionService.cursor(event), "provider review", provider).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, controller.adminSearchFiltered("GLOBAL_PROVIDER", null, null,
                null, null, null, null, null, 1, null, "invalid", "provider review", provider).getStatus());
    }

    @Test
    void deniesMissingScopeRoleOrReasonBeforeStorageAccess() {
        AuditAccessController controller = new AuditAccessController(null);
        UUID institution = UUID.randomUUID();
        Authentication authentication = Authentication.build("operator", List.of("audit-reader"),
                Map.of("institution_id", institution.toString()));

        assertEquals(HttpStatus.FORBIDDEN, controller.search(null, null, null, null, null, null, 50, null, authentication).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.search(null, null, null, null, null, null, 50, "review", null).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.search(null, null, null, null, null, null, 50, "review",
                Authentication.build("student", List.of(), Map.of("institution_id", institution.toString())))
                .getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, controller.search(null, null, null, null, null, null, 101, "review", authentication).getStatus());
        assertTrue(controller.search(null, null, null, null, null, null, 0, "review", authentication).getStatus().equals(HttpStatus.BAD_REQUEST));
    }

    @Test
    void mapsSuccessfulSearchAndStorageFailures() {
        UUID institution = UUID.randomUUID();
        Authentication authentication = Authentication.build("operator", List.of("audit-reader"),
                Map.of("institution_id", institution.toString()));
        AuditIngestionService.AuditEvent event = new AuditIngestionService.AuditEvent(UUID.randomUUID(),
                "actor-hash", institution, "registration", UUID.randomUUID(), "SUCCESS", Instant.now(),
                UUID.randomUUID(), null, "standard");

        assertEquals(HttpStatus.OK, new AuditAccessController(new StubAuditService(List.of(event), null))
                .search("registration", null, null, null, null, null, 50, "review", authentication).getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, new AuditAccessController(new StubAuditService(null,
                new IllegalArgumentException())).search(null, null, null, null, null, null, 50, "review", authentication).getStatus());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, new AuditAccessController(new StubAuditService(null,
                new AuditIngestionService.AuditIngestionException("storage unavailable")))
                .search(null, null, null, null, null, null, 50, "review", authentication).getStatus());
    }

    @Test
    void exportsSanitizedCsvWithBoundedFormatAndScope() {
        UUID institution = UUID.randomUUID();
        Authentication authentication = Authentication.build("operator", List.of("audit-reader"),
                Map.of("institution_id", institution.toString()));
        AuditIngestionService.AuditEvent event = new AuditIngestionService.AuditEvent(UUID.randomUUID(),
                "actor-hash", institution, "registration,review", UUID.randomUUID(), "SUCCESS", Instant.now(),
                UUID.randomUUID(), null, "standard");
        AuditAccessController controller = new AuditAccessController(new StubAuditService(List.of(event), null));

        HttpResponse<?> response = controller.export("registration", null, null, null, null, null, 10, "csv", "review", authentication);
        assertEquals(HttpStatus.OK, response.getStatus());
        assertEquals(MediaType.TEXT_CSV_TYPE, response.getContentType().orElseThrow());
        assertTrue(response.body().toString().contains("registration,review"));
        assertEquals(HttpStatus.BAD_REQUEST, controller.export(null, null, null, null, null, null, 10, "json", "review", authentication).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.export(null, null, null, null, null, null, 10, "csv", "review", null).getStatus());
    }

    private static final class StubAuditService extends AuditIngestionService {
        private final List<AuditEvent> events;
        private final RuntimeException failure;

        private StubAuditService(List<AuditEvent> events, RuntimeException failure) {
            super(null);
            this.events = events;
            this.failure = failure;
        }

        @Override
        public List<AuditEvent> search(UUID institutionId, String action, int limit) {
            if (failure != null) {
                throw failure;
            }
            return new ArrayList<>(events);
        }

        @Override
        public List<AuditEvent> searchGlobal(String actorHash, UUID targetId, String action, String outcome,
                                             Instant from, Instant to, UUID correlationId, String cursor, int limit) {
            if (failure != null) throw failure;
            if ("invalid".equals(cursor)) throw new IllegalArgumentException("invalid cursor");
            return new ArrayList<>(events);
        }

        @Override
        public List<AuditEvent> search(UUID institutionId, String actorHash, UUID targetId, String action,
                                       String outcome, Instant from, Instant to, int limit) {
            return search(institutionId, action, limit);
        }

        @Override
        public List<AuditEvent> searchGlobal(String actorHash, UUID targetId, String action, String outcome,
                                             Instant from, Instant to, int limit) {
            return search(null, action, limit);
        }
    }
}
