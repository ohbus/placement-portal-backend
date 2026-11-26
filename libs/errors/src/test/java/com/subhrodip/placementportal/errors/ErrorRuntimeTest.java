package com.subhrodip.placementportal.errors;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ErrorRuntimeTest {
    private static final UUID REQUEST_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void catalogHasUniqueStableIdentities() {
        assertFalse(ErrorCatalog.all().isEmpty());
        assertEquals(ErrorCatalog.all().size(), ErrorCatalog.all().stream()
                .map(ErrorDefinition::numericCode).distinct().count());
        assertEquals(ErrorCatalog.all().size(), ErrorCatalog.all().stream()
                .map(ErrorDefinition::errorName).distinct().count());
        assertTrue(ErrorCatalog.all().stream().allMatch(ErrorCatalog::contains));
    }

    @Test
    void factoryCreatesCompatibleProblemWithRequestAndCorrelationIds() {
        var factory = new ProblemDetailsFactory(Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
        var problem = factory.create(ErrorCatalog.IDEMPOTENCY_CONFLICT, REQUEST_ID);

        assertEquals(409, problem.status());
        assertEquals("STATE_CONFLICT", problem.code());
        assertEquals("IDEMPOTENCY_CONFLICT", problem.errorName());
        assertEquals(REQUEST_ID, problem.requestId());
        assertEquals(REQUEST_ID, problem.correlationId());
        assertEquals(Instant.parse("2026-01-01T00:00:00Z"), problem.timestamp());
        assertEquals("https://contracts.placementportal.local/errors/IDEMPOTENCY_CONFLICT", problem.type());
    }

    @Test
    void rateLimitMetadataMatchesAuthoritativeCatalog() {
        var definition = ErrorCatalog.RATE_LIMIT_EXCEEDED;

        assertEquals("Too many requests were received; retry after the indicated delay.", definition.safeDetail());
        assertEquals("gateway", definition.owner());
        assertEquals("docs/operations/runbooks/errors/rate_limit_exceeded.md", definition.runbook());
        assertEquals("RETRY_AFTER", definition.retryPolicy().name());
        assertEquals(429, definition.httpStatus());
    }

    @Test
    void governedExceptionRejectsUncatalogedDefinitionAndKeepsSafeMessage() {
        var uncataloged = new ErrorDefinition(
                "INTERNAL_ERROR", 999999, "NOT_CATALOGED", "Internal", "safe", "errors.test", 500,
                "placement-platform", "test", "docs/operations/errors/test.md", ErrorSeverity.ERROR,
                RetryPolicy.NEVER, DisclosurePolicy.INTERNAL_REDACTED, ErrorLayer.SHARED_RUNTIME, ErrorCategory.INTERNAL);

        assertThrows(IllegalArgumentException.class, () -> new GovernedException(uncataloged));
        var exception = new GovernedException(ErrorCatalog.UNEXPECTED_INTERNAL_ERROR,
                new IllegalStateException("database password=do-not-expose"));
        assertEquals("UNEXPECTED_INTERNAL_ERROR", exception.getMessage());
        assertNotNull(exception.getCause());
    }

    @Test
    void diagnosticsAndViolationsAreBoundedAndSanitized() {
        var diagnostics = ErrorDiagnostics.of(Map.of(
                "authorization", "Bearer very-secret-token",
                "attempt", "2"));
        assertEquals(SensitiveDataSanitizer.REDACTED, diagnostics.values().get("authorization"));
        assertEquals("2", diagnostics.values().get("attempt"));

        var violation = new ProblemDetails.Violation("password", "invalid", "errors.password.invalid", "secret");
        assertEquals(SensitiveDataSanitizer.REDACTED, violation.rejectedValue());
        assertThrows(IllegalArgumentException.class, () -> ErrorDiagnostics.of(Map.of(
                "a", "1", "b", "2", "c", "3", "d", "4", "e", "5", "f", "6", "g", "7", "h", "8", "i", "9")));
    }

    @Test
    void telemetryUsesOnlyBoundedStableLabels() {
        var labels = ErrorTelemetry.metricLabels(ErrorCatalog.ACCESS_DENIED, "gateway-service");
        assertEquals("AUTHORIZATION_ERROR", labels.get("code"));
        assertEquals("4xx", labels.get("statusClass"));
        assertFalse(labels.containsKey("requestId"));
        assertEquals("authorization.check", ErrorTelemetry.traceAttributes(
                ErrorCatalog.ACCESS_DENIED, "authorization.check").get("error.operation"));
    }
}
