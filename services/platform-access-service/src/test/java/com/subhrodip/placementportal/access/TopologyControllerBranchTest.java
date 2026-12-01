package com.subhrodip.placementportal.access;

import io.micronaut.http.HttpResponse;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class TopologyControllerBranchTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID RELATED = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final String CORRELATION = "00000000-0000-0000-0000-000000000010";
    private static final String TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    private static final String REASON = "synthetic topology test";
    private static final Campus CAMPUS = new Campus(RELATED, INSTITUTION, "Synthetic campus", true);
    private static final Department DEPARTMENT = new Department(RELATED, INSTITUTION, null, "Synthetic department", true);
    private static final AffiliationRelationship RELATIONSHIP = new AffiliationRelationship(RELATED, INSTITUTION, RELATED, "AFFILIATED_WITH", true);

    @Test
    void returnsEachScopedPageAndCreatedResource() {
        StubService service = new StubService();
        TopologyController controller = new TopologyController(service);
        assertSame(service.campuses, list(controller, "campus", CORRELATION).body());
        assertSame(service.departments, list(controller, "department", CORRELATION).body());
        assertSame(service.relationships, list(controller, "relationship", CORRELATION).body());
        for (String kind : List.of("campus", "department", "relationship")) {
            HttpResponse<?> response = create(controller, kind, CORRELATION, "MFA_RECENT", false);
            assertEquals(201, response.code());
            assertSame(switch (kind) { case "campus" -> CAMPUS; case "department" -> DEPARTMENT; default -> RELATIONSHIP; }, response.body());
        }
        assertEquals(6, service.calls);
    }

    @Test
    void rejectsMalformedContextAndMissingAssuranceBeforeServiceInvocation() {
        StubService service = new StubService();
        TopologyController controller = new TopologyController(service);
        for (String kind : List.of("campus", "department", "relationship")) {
            assertEquals(400, list(controller, kind, "bad").code());
            assertEquals(400, create(controller, kind, "bad", "MFA_RECENT", false).code());
            assertEquals(400, create(controller, kind, CORRELATION, null, true).code());
            assertEquals(400, create(controller, kind, CORRELATION, null, false).code());
        }
        assertEquals(0, service.calls);
    }

    @Test
    void auditsAuthorizationDenialsExceptInvalidIdentityAndInvalidRequest() {
        for (PlatformError error : List.of(PlatformError.AUTHORIZATION_DENIED, PlatformError.INVALID_TOKEN, PlatformError.INVALID_REQUEST)) {
            StubService service = new StubService();
            service.failure = new AuthorizationService.AccessDeniedException(error);
            HttpResponse<?> response = list(new TopologyController(service), "campus", CORRELATION);
            assertEquals(error.status().getCode(), response.code());
            assertEquals("application/problem+json", response.getContentType().orElseThrow().toString());
            assertEquals(error == PlatformError.AUTHORIZATION_DENIED ? 1 : 0, service.denials);
        }
    }

    @Test
    void mapsGovernedServiceFailureForReadsAndCommands() {
        StubService service = new StubService();
        service.failure = new PlatformException(PlatformError.DATABASE_UNAVAILABLE);
        TopologyController controller = new TopologyController(service);
        for (String kind : List.of("campus", "department", "relationship")) {
            assertEquals(503, list(controller, kind, CORRELATION).code());
            assertEquals(503, create(controller, kind, CORRELATION, "MFA_RECENT", false).code());
        }
        assertEquals(0, service.denials);
    }

    private static HttpResponse<?> list(TopologyController controller, String kind, String correlation) {
        return switch (kind) {
            case "campus" -> controller.listCampuses(null, INSTITUTION, 25, null, REASON, correlation, TRACE);
            case "department" -> controller.listDepartments(null, INSTITUTION, 25, null, REASON, correlation, TRACE);
            default -> controller.listRelationships(null, INSTITUTION, 25, null, REASON, correlation, TRACE);
        };
    }

    private static HttpResponse<?> create(TopologyController controller, String kind, String correlation, String mfa, boolean missing) {
        return switch (kind) {
            case "campus" -> controller.createCampus(null, missing ? null : new CampusCommand(INSTITUTION, CAMPUS.name(), true, REASON, mfa), "synthetic-key", correlation, TRACE);
            case "department" -> controller.createDepartment(null, missing ? null : new DepartmentCommand(INSTITUTION, null, DEPARTMENT.name(), true, REASON, mfa), "synthetic-key", correlation, TRACE);
            default -> controller.createRelationship(null, missing ? null : new RelationshipCommand(INSTITUTION, RELATED, "AFFILIATED_WITH", true, REASON, mfa), "synthetic-key", correlation, TRACE);
        };
    }

    private static final class StubService extends TopologyService {
        final CampusPage campuses = new CampusPage(List.of(CAMPUS), 25, null, false);
        final DepartmentPage departments = new DepartmentPage(List.of(DEPARTMENT), 25, null, false);
        final RelationshipPage relationships = new RelationshipPage(List.of(RELATIONSHIP), 25, null, false);
        int calls;
        int denials;
        RuntimeException failure;

        StubService() { super(null, null, null); }

        private void invoke(UUID institutionId, UUID correlationId) {
            assertEquals(INSTITUTION, institutionId);
            assertEquals(UUID.fromString(CORRELATION), correlationId);
            calls++;
            if (failure != null) throw failure;
        }

        @Override
        public CampusPage listCampuses(Authentication authentication, UUID institutionId, int limit, String cursor, String reason, UUID correlationId, String traceparent) {
            invoke(institutionId, correlationId);
            return campuses;
        }

        @Override
        public DepartmentPage listDepartments(Authentication authentication, UUID institutionId, int limit, String cursor, String reason, UUID correlationId, String traceparent) {
            invoke(institutionId, correlationId);
            return departments;
        }

        @Override
        public RelationshipPage listRelationships(Authentication authentication, UUID institutionId, int limit, String cursor, String reason, UUID correlationId, String traceparent) {
            invoke(institutionId, correlationId);
            return relationships;
        }

        @Override
        public CreateCampusResult createCampus(Authentication authentication, CampusCommand command, String key, UUID correlationId, String traceparent) {
            invoke(command.institutionId(), correlationId);
            return new CreateCampusResult(CAMPUS, false);
        }

        @Override
        public CreateDepartmentResult createDepartment(Authentication authentication, DepartmentCommand command, String key, UUID correlationId, String traceparent) {
            invoke(command.institutionId(), correlationId);
            return new CreateDepartmentResult(DEPARTMENT, false);
        }

        @Override
        public CreateRelationshipResult createRelationship(Authentication authentication, RelationshipCommand command, String key, UUID correlationId, String traceparent) {
            invoke(command.institutionId(), correlationId);
            return new CreateRelationshipResult(RELATIONSHIP, false);
        }

        @Override
        public void recordDenied(Authentication authentication, String action, UUID institutionId, String reason, UUID correlationId, String traceparent) {
            assertEquals("topology.campus.list", action);
            assertEquals(REASON, reason);
            assertEquals(INSTITUTION, institutionId);
            denials++;
        }
    }
}
