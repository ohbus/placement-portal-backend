package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ProblemDetails;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class PlatformErrorHandlerTest {
    private static final String CORRELATION_ID = "00000000-0000-0000-0000-000000000010";
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Test
    void handlersRejectInvalidContextAsMalformedWithoutUsingItForTheProblemId() {
        HttpRequest<?> request = HttpRequest.GET("/api/v1/topology/institutions")
                .header("X-Correlation-Id", "not-a-uuid")
                .header("traceparent", TRACEPARENT);

        ProblemDetails exceptionProblem = body(new PlatformExceptionHandler().handle(
                request, new PlatformException(PlatformError.AUTHORIZATION_DENIED)));
        ProblemDetails unexpectedProblem = body(new PlatformUnexpectedExceptionHandler().handle(
                request, new IllegalStateException("synthetic failure")));

        assertEquals("MALFORMED_REQUEST", exceptionProblem.errorName());
        assertEquals("MALFORMED_REQUEST", unexpectedProblem.errorName());
        assertNotNull(exceptionProblem.requestId());
        assertNotNull(unexpectedProblem.requestId());
    }

    @Test
    void handlersPreserveValidCorrelationForGovernedFailures() {
        HttpRequest<?> request = HttpRequest.GET("/api/v1/topology/institutions")
                .header("X-Correlation-Id", CORRELATION_ID)
                .header("traceparent", TRACEPARENT);

        ProblemDetails problem = body(new PlatformExceptionHandler().handle(
                request, new PlatformException(PlatformError.AUTHORIZATION_DENIED)));

        assertEquals("AUTHORIZATION_ERROR", problem.code());
        assertEquals(CORRELATION_ID, problem.requestId().toString());
        assertEquals(CORRELATION_ID, problem.correlationId().toString());
    }

    @Test
    void unexpectedFailureDoesNotExposeExceptionDetails() {
        HttpRequest<?> request = HttpRequest.GET("/api/v1/topology/institutions")
                .header("X-Correlation-Id", CORRELATION_ID)
                .header("traceparent", TRACEPARENT);

        ProblemDetails problem = body(new PlatformUnexpectedExceptionHandler().handle(
                request, new IllegalStateException("secret SQL and token details")));

        assertEquals("UNEXPECTED_INTERNAL_ERROR", problem.errorName());
        assertEquals("The operation could not be completed.", problem.detail());
    }

    private static ProblemDetails body(HttpResponse<?> response) {
        return (ProblemDetails) response.body();
    }
}
