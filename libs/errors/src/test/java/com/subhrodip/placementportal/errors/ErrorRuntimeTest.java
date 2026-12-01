package com.subhrodip.placementportal.errors;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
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

    @Test
    void catalogLookupAndIdentityValidationAreFailClosed() {
        assertEquals(ErrorCatalog.ACCESS_DENIED, ErrorCatalog.require("ACCESS_DENIED"));
        assertThrows(NullPointerException.class, () -> ErrorCatalog.require("UNKNOWN"));
        assertEquals(ErrorCatalog.ACCESS_DENIED, ErrorCatalog.byNumericCode(900201));
        assertEquals(null, ErrorCatalog.byNumericCode(123456));
        assertFalse(ErrorCatalog.contains(null));
        assertFalse(ErrorCatalog.contains(new ErrorDefinition(
                "TEST", 999998, "NOT_CATALOGED", "Title", "detail", "test.detail", 500,
                "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER,
                DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL)));

        var byName = new LinkedHashMap<String, ErrorDefinition>();
        var byCode = new LinkedHashMap<Integer, ErrorDefinition>();
        ErrorCatalog.register(byName, byCode, ErrorCatalog.ACCESS_DENIED);
        assertEquals(ErrorCatalog.ACCESS_DENIED, byName.get("ACCESS_DENIED"));
        assertThrows(ExceptionInInitializerError.class,
                () -> ErrorCatalog.register(byName, byCode, ErrorCatalog.ACCESS_DENIED));
        var differentNameSameCode = new ErrorDefinition(
                "TEST", 900201, "OTHER_ERROR", "Title", "detail", "test.detail", 500,
                "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER,
                DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL);
        assertThrows(ExceptionInInitializerError.class,
                () -> ErrorCatalog.register(byName, byCode, differentNameSameCode));
    }

    @Test
    void errorDefinitionValidatesEveryBoundary() {
        var base = new Object[] {"TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500,
                "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER,
                DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL};
        assertThrows(IllegalArgumentException.class, () -> new ErrorDefinition(null, 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(IllegalArgumentException.class, () -> new ErrorDefinition("TEST", 99999, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(IllegalArgumentException.class, () -> new ErrorDefinition("TEST", 999998, "bad", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(IllegalArgumentException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(IllegalArgumentException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "bad key!", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(IllegalArgumentException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 399, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(IllegalArgumentException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 600, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(IllegalArgumentException.class, () -> new ErrorDefinition("TEST", 1_000_000, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(IllegalArgumentException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "t".repeat(161), "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(IllegalArgumentException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "d".repeat(513), "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(IllegalArgumentException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "s".repeat(81), "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(IllegalArgumentException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "o".repeat(121), "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(IllegalArgumentException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "r".repeat(201), ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertDoesNotThrow(() -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", null, 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertDoesNotThrow(() -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(NullPointerException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", null, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(NullPointerException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, null, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(NullPointerException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, null, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL));
        assertThrows(NullPointerException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, null, ErrorCategory.INTERNAL));
        assertThrows(NullPointerException.class, () -> new ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, null));
        assertNotNull(base);
    }

    @Test
    void sanitizerCoversSensitiveAndBoundaryValues() {
        assertEquals(null, SensitiveDataSanitizer.sanitize(null, null));
        assertEquals("value", SensitiveDataSanitizer.sanitize(null, " value "));
        for (String field : List.of("password", "token", "secret", "authorization", "cookie", "apiKey", "credential", "stackTrace", "cause", "message", "sqlText")) {
            assertEquals(SensitiveDataSanitizer.REDACTED, SensitiveDataSanitizer.sanitize(field, "value"));
        }
        assertEquals(SensitiveDataSanitizer.REDACTED, SensitiveDataSanitizer.sanitize("field", "bearer abc"));
        assertEquals(SensitiveDataSanitizer.REDACTED, SensitiveDataSanitizer.sanitize("field", "person@example.test"));
        assertEquals("person@example.test with text", SensitiveDataSanitizer.sanitize("field", "person@example.test with text"));
        assertEquals(null, SensitiveDataSanitizer.truncate(null));
        assertEquals("short", SensitiveDataSanitizer.truncate("short"));
        assertEquals(128, SensitiveDataSanitizer.truncate("x".repeat(200)).length());
    }

    @Test
    void problemDetailsAndFactoryRejectInvalidValues() {
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails("", "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", REQUEST_ID, Instant.now(), REQUEST_ID, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails(null, "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", REQUEST_ID, Instant.now(), REQUEST_ID, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails("type", "", 400, "detail", null, "CODE", 100000, "ERROR", "source", REQUEST_ID, Instant.now(), REQUEST_ID, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails("type", null, 400, "detail", null, "CODE", 100000, "ERROR", "source", REQUEST_ID, Instant.now(), REQUEST_ID, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails("type", "title", 399, "detail", null, "CODE", 100000, "ERROR", "source", REQUEST_ID, Instant.now(), REQUEST_ID, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails("type", "title", 600, "detail", null, "CODE", 100000, "ERROR", "source", REQUEST_ID, Instant.now(), REQUEST_ID, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails("type", "title", 400, "detail", null, "CODE", 99999, "ERROR", "source", REQUEST_ID, Instant.now(), REQUEST_ID, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails("type", "title", 400, "detail", null, "CODE", 1_000_000, "ERROR", "source", REQUEST_ID, Instant.now(), REQUEST_ID, null, List.of()));
        assertThrows(NullPointerException.class, () -> new ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", null, Instant.now(), REQUEST_ID, null, List.of()));
        assertThrows(NullPointerException.class, () -> new ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", REQUEST_ID, null, REQUEST_ID, null, List.of()));
        assertThrows(NullPointerException.class, () -> new ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", REQUEST_ID, Instant.now(), null, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails("type", "title", 400, "detail", null, null, 100000, "ERROR", "source", REQUEST_ID, Instant.now(), REQUEST_ID, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, null, "source", REQUEST_ID, Instant.now(), REQUEST_ID, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", null, REQUEST_ID, Instant.now(), REQUEST_ID, null, List.of()));
        assertDoesNotThrow(() -> new ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", REQUEST_ID, Instant.now(), REQUEST_ID, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails("type", "title", 400, "d".repeat(513), null, "CODE", 100000, "ERROR", "source", REQUEST_ID, Instant.now(), REQUEST_ID, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "s".repeat(81), REQUEST_ID, Instant.now(), REQUEST_ID, null, List.of()));
        var violations = new ArrayList<ProblemDetails.Violation>();
        for (int i = 0; i < 51; i++) violations.add(new ProblemDetails.Violation("field" + i, "bad", null, null));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", REQUEST_ID, Instant.now(), REQUEST_ID, null, violations));
        assertEquals("message", new ProblemDetails.Violation("field", "message", "", "ok").message());
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails.Violation("", "message", null, null));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails.Violation(null, "message", null, null));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails.Violation("field", "", null, null));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails.Violation("field", null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails.Violation("field", "message", "x".repeat(161), null));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails.Violation("f".repeat(257), "message", null, null));
        assertThrows(IllegalArgumentException.class, () -> new ProblemDetails.Violation("field", "m".repeat(513), null, null));
        assertDoesNotThrow(() -> new ProblemDetails.Violation("field", "message", "", null));
        var factory = new ProblemDetailsFactory();
        assertNotNull(factory.create(new GovernedException(ErrorCatalog.ACCESS_DENIED), REQUEST_ID));
        assertNotNull(factory.create(ErrorCatalog.ACCESS_DENIED, REQUEST_ID, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> factory.create(new ErrorDefinition(
                "TEST", 999998, "NOT_CATALOGED", "Title", "detail", "test.detail", 500,
                "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER,
                DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL), REQUEST_ID));
    }

    @Test
    void diagnosticsAndTelemetryBoundOptionalInputs() {
        assertTrue(ErrorDiagnostics.empty().values().isEmpty());
        assertThrows(NullPointerException.class, () -> ErrorDiagnostics.of(null));
        assertThrows(IllegalArgumentException.class, () -> ErrorDiagnostics.of(Map.of("bad key", "value")));
        assertThrows(NullPointerException.class, () -> ErrorDiagnostics.of(Map.of("key", (String) null)));
        var nullKey = new HashMap<String, String>();
        nullKey.put(null, "value");
        assertThrows(IllegalArgumentException.class, () -> ErrorDiagnostics.of(nullKey));
        assertEquals("unknown", ErrorTelemetry.metricLabels(ErrorCatalog.ACCESS_DENIED, null).get("service"));
        assertEquals("unknown", ErrorTelemetry.metricLabels(ErrorCatalog.ACCESS_DENIED, "").get("service"));
        assertEquals(80, ErrorTelemetry.metricLabels(ErrorCatalog.ACCESS_DENIED, "s".repeat(100)).get("service").length());
        assertEquals("unknown", ErrorTelemetry.traceAttributes(ErrorCatalog.ACCESS_DENIED, null).get("error.operation"));
        assertEquals(120, ErrorTelemetry.traceAttributes(ErrorCatalog.ACCESS_DENIED, "o".repeat(200)).get("error.operation").length());
    }
}
