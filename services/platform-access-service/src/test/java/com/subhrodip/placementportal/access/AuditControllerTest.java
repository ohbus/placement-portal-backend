package com.subhrodip.placementportal.access;

import io.micronaut.http.HttpResponse;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditControllerTest {
    @Test
    void malformedContextStopsBeforeSearch() {
        assertEquals(400, search(new AuditController(null), "bad").code());
    }

    @Test
    void returnsSuccessfulPage() {
        StubSearch service = new StubSearch(null);
        assertEquals(200, search(new AuditController(service), null).code());
        assertFalse(service.denied);
    }

    @Test
    void auditsAuthorizationDenialsButNotMalformedRequestsOrTokens() {
        for (PlatformError error : new PlatformError[]{PlatformError.INVALID_TOKEN, PlatformError.INVALID_REQUEST,
                PlatformError.MFA_REQUIRED, PlatformError.AUTHORIZATION_DENIED}) {
            StubSearch service = new StubSearch(new AuthorizationService.AccessDeniedException(error));
            HttpResponse<?> response = search(new AuditController(service), null);
            assertEquals(error.status().getCode(), response.code());
            assertEquals(error != PlatformError.INVALID_TOKEN && error != PlatformError.INVALID_REQUEST, service.denied);
            assertTrue(response.getContentType().orElseThrow().toString().contains("application/problem+json"));
        }
    }

    @Test
    void mapsServiceFailureToProblemResponse() {
        StubSearch service = new StubSearch(new PlatformException(PlatformError.DATABASE_UNAVAILABLE));
        assertEquals(503, search(new AuditController(service), null).code());
        assertFalse(service.denied);
    }

    private static HttpResponse<?> search(AuditController controller, String correlation) {
        return controller.search(null, 25, null, "from", "to", null, null, null, null,
                null, null, null, null, "synthetic review", correlation == null ? "00000000-0000-0000-0000-000000000001" : correlation,
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
    }

    private static final class StubSearch extends AuditSearchService {
        private final RuntimeException failure;
        private boolean denied;

        StubSearch(RuntimeException failure) {
            super(null, null);
            this.failure = failure;
        }

        @Override
        public AuditPage search(Authentication authentication, int requestedLimit, String cursor,
                                String from, String to, String actorIssuer, String actorSubject, String action,
                                String outcome, UUID correlationId, String traceparent, UUID institutionId,
                                String scope, String reason, UUID requestCorrelation, String requestTraceparent) {
            if (failure != null) throw failure;
            return new AuditPage(List.of(), requestedLimit, null, false);
        }

        @Override
        public void recordDenied(Authentication authentication, String reason, UUID correlationId, String traceparent) {
            denied = true;
        }
    }
}
