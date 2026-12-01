package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ProblemDetails;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class InstitutionControllerTest {
    private static final String CORRELATION = "00000000-0000-0000-0000-000000000010";
    private static final String TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    private static final InstitutionCommand COMMAND = new InstitutionCommand(
            "Synthetic university", "UNIVERSITY", null, "support review", "MFA_RECENT");

    @Test
    void returnsSuccessfulPagesWithDefaultAndExplicitLimits() {
        StubService service = new StubService();
        InstitutionController controller = new InstitutionController(service);
        assertSame(service.page, controller.list(null, CORRELATION, TRACE, "support review", null, null).body());
        assertEquals(25, service.limit);
        assertSame(service.page, controller.list(null, CORRELATION, TRACE, "support review", 7, "cursor").body());
        assertEquals(7, service.limit);
        assertEquals("cursor", service.cursor);
    }

    @Test
    void rejectsMalformedContextAndMissingMfaBeforeCallingService() {
        InstitutionController controller = new InstitutionController(null);
        assertEquals(400, controller.list(null, "invalid", TRACE, "support review", 1, null).code());
        assertEquals(400, controller.create(null, "synthetic-key", "invalid", TRACE, COMMAND).code());
        assertEquals(400, controller.create(null, "synthetic-key", CORRELATION, TRACE, null).code());
        assertEquals(400, controller.create(null, "synthetic-key", CORRELATION, TRACE,
                new InstitutionCommand("Synthetic", "UNIVERSITY", null, "support", null)).code());
    }

    @Test
    void returnsCreatedInstitution() {
        StubService service = new StubService();
        var response = new InstitutionController(service).create(null, "synthetic-key", CORRELATION, TRACE, COMMAND);
        assertEquals(201, response.code());
        assertSame(service.institution, response.body());
    }

    @Test
    void mapsListDenialsAndAuditsOnlyAuthenticatedDenials() {
        for (PlatformError error : List.of(PlatformError.INVALID_REQUEST, PlatformError.INVALID_TOKEN,
                PlatformError.TOPOLOGY_SCOPE_DENIED, PlatformError.MFA_REQUIRED)) {
            StubService service = new StubService();
            service.failure = new AuthorizationService.AccessDeniedException(error);
            var response = new InstitutionController(service).list(null, CORRELATION, TRACE, "support review", 1, null);
            assertProblem(response.body(), error);
            assertEquals(error.status().getCode(), response.code());
            assertEquals(error == PlatformError.INVALID_REQUEST || error == PlatformError.INVALID_TOKEN
                    ? List.of() : List.of("topology.institution.list"), service.denials);
        }
    }

    @Test
    void mapsCreateDenialsAndAuditsOnlyAuthenticatedDenials() {
        for (PlatformError error : List.of(PlatformError.INVALID_REQUEST, PlatformError.INVALID_TOKEN,
                PlatformError.TOPOLOGY_SCOPE_DENIED, PlatformError.MFA_REQUIRED)) {
            StubService service = new StubService();
            service.failure = new AuthorizationService.AccessDeniedException(error);
            var response = new InstitutionController(service).create(null, "synthetic-key", CORRELATION, TRACE, COMMAND);
            assertProblem(response.body(), error);
            assertEquals(error.status().getCode(), response.code());
            assertEquals(error == PlatformError.INVALID_REQUEST || error == PlatformError.INVALID_TOKEN
                    ? List.of() : List.of("topology.institution.create"), service.denials);
        }
    }

    @Test
    void mapsInvalidRequestsAndIdempotencyConflicts() {
        StubService service = new StubService();
        InstitutionController controller = new InstitutionController(service);
        service.failure = new InstitutionService.InvalidRequestException(PlatformError.INVALID_CURSOR);
        assertProblem(controller.list(null, CORRELATION, TRACE, "support", 1, "invalid").body(), PlatformError.INVALID_CURSOR);
        service.failure = new InstitutionService.InvalidRequestException(PlatformError.IDEMPOTENCY_KEY_INVALID);
        assertProblem(controller.create(null, "short", CORRELATION, TRACE, COMMAND).body(), PlatformError.IDEMPOTENCY_KEY_INVALID);
        service.failure = new InstitutionService.ConflictException(PlatformError.IDEMPOTENCY_CONFLICT);
        var conflict = controller.create(null, "synthetic-key", CORRELATION, TRACE, COMMAND);
        assertEquals(409, conflict.code());
        assertProblem(conflict.body(), PlatformError.IDEMPOTENCY_CONFLICT);
    }

    private static void assertProblem(Object body, PlatformError error) {
        ProblemDetails problem = (ProblemDetails) body;
        assertEquals(error.definition().code(), problem.code());
        assertEquals(UUID.fromString(CORRELATION), problem.correlationId());
    }

    private static final class StubService extends InstitutionService {
        private final Institution institution = new Institution(UUID.randomUUID(), "Synthetic", "UNIVERSITY", null, true);
        private final InstitutionPage page = new InstitutionPage(List.of(institution), 25, null, false);
        private final List<String> denials = new ArrayList<>();
        private RuntimeException failure;
        private int limit;
        private String cursor;

        private StubService() {
            super(null, null, null);
        }

        @Override
        public InstitutionPage list(Authentication authentication, int requestedLimit, String requestedCursor,
                                    String reason, UUID correlationId, String traceparent) {
            if (failure != null) {
                throw failure;
            }
            limit = requestedLimit;
            cursor = requestedCursor;
            return page;
        }

        @Override
        public CreateResult create(Authentication authentication, InstitutionCommand command, String key,
                                   UUID correlationId, UUID causationId, String traceparent) {
            if (failure != null) {
                throw failure;
            }
            return new CreateResult(institution, false);
        }

        @Override
        public void recordDenied(Authentication authentication, String action, String reason, UUID correlationId,
                                 String traceparent) {
            denials.add(action);
            assertEquals("support review", reason);
            assertEquals(UUID.fromString(CORRELATION), correlationId);
            assertEquals(TRACE, traceparent);
        }
    }
}
