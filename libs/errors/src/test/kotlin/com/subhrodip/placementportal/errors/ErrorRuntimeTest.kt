package com.subhrodip.placementportal.errors

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ErrorRuntimeTest {
    private val requestId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    @Test fun catalogHasUniqueStableIdentities() { assertTrue(ErrorCatalog.all().isNotEmpty()); assertEquals(ErrorCatalog.all().size, ErrorCatalog.all().map { it.numericCode }.distinct().size); assertEquals(ErrorCatalog.all().size, ErrorCatalog.all().map { it.errorName }.distinct().size); assertTrue(ErrorCatalog.all().all { ErrorCatalog.contains(it) }) }
    @Test fun factoryCreatesCompatibleProblem() { val problem = ProblemDetailsFactory(Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)).create(ErrorCatalog.IDEMPOTENCY_CONFLICT, requestId); assertEquals(409, problem.status); assertEquals("STATE_CONFLICT", problem.code); assertEquals("IDEMPOTENCY_CONFLICT", problem.errorName); assertEquals(requestId, problem.requestId); assertEquals(requestId, problem.correlationId); assertEquals("https://contracts.placementportal.local/errors/IDEMPOTENCY_CONFLICT", problem.type) }
    @Test fun rateLimitMetadataMatchesCatalog() { val definition = ErrorCatalog.RATE_LIMIT_EXCEEDED; assertEquals("gateway", definition.owner); assertEquals("docs/operations/runbooks/errors/rate_limit_exceeded.md", definition.runbook); assertEquals(429, definition.httpStatus) }
    @Test fun governedExceptionRejectsUncatalogedDefinition() { val uncataloged = ErrorDefinition("INTERNAL_ERROR", 999999, "NOT_CATALOGED", "Internal", "safe", "errors.test", 500, "placement-platform", "test", "docs/operations/errors/test.md", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.INTERNAL_REDACTED, ErrorLayer.SHARED_RUNTIME, ErrorCategory.INTERNAL); assertThrows(IllegalArgumentException::class.java) { GovernedException(uncataloged) }; val exception = GovernedException(ErrorCatalog.UNEXPECTED_INTERNAL_ERROR, IllegalStateException("database password=do-not-expose")); assertEquals("UNEXPECTED_INTERNAL_ERROR", exception.message); assertNotNull(exception.cause) }
    @Test fun diagnosticsAndViolationsAreBoundedAndSanitized() { val diagnostics = ErrorDiagnostics.of(mapOf("authorization" to "Bearer very-secret-token", "attempt" to "2")); assertEquals(SensitiveDataSanitizer.REDACTED, diagnostics.values["authorization"]); assertEquals("2", diagnostics.values["attempt"]); val violation = ProblemDetails.Violation("password", "invalid", "errors.password.invalid", "secret"); assertEquals(SensitiveDataSanitizer.REDACTED, violation.rejectedValue); assertEquals(SensitiveDataSanitizer.REDACTED, violation.rejectedValue()); assertNull(ProblemDetails.Violation("email", "invalid", null, null).rejectedValue()); assertEquals(SensitiveDataSanitizer.REDACTED, ProblemDetails.Violation("email", "invalid", null, "student@example.test").rejectedValue()); assertThrows(IllegalArgumentException::class.java) { ErrorDiagnostics.of((1..9).associate { ('a'.code + it).toChar().toString() to it.toString() }) } }
    @Test fun telemetryUsesOnlyBoundedStableLabels() { val labels = ErrorTelemetry.metricLabels(ErrorCatalog.ACCESS_DENIED, "gateway-service"); assertEquals("AUTHORIZATION_ERROR", labels["code"]); assertEquals("4xx", labels["statusClass"]); assertFalse(labels.containsKey("requestId")); assertEquals("authorization.check", ErrorTelemetry.traceAttributes(ErrorCatalog.ACCESS_DENIED, "authorization.check")["error.operation"]) }
    @Test fun sanitizerCoversSensitiveAndBoundaryValues() { assertNull(SensitiveDataSanitizer.sanitize(null, null)); assertEquals("value", SensitiveDataSanitizer.sanitize(null, " value ")); assertEquals(SensitiveDataSanitizer.REDACTED, SensitiveDataSanitizer.sanitize("password", "value")); assertEquals(SensitiveDataSanitizer.REDACTED, SensitiveDataSanitizer.sanitize("field", "bearer abc")); assertEquals(SensitiveDataSanitizer.REDACTED, SensitiveDataSanitizer.sanitize("field", " Bearer secret-jwt")); assertEquals(SensitiveDataSanitizer.REDACTED, SensitiveDataSanitizer.sanitize("field", "Bearer secret-jwt ")); assertEquals(SensitiveDataSanitizer.REDACTED, SensitiveDataSanitizer.sanitize("field", "person@example.test")); assertEquals(SensitiveDataSanitizer.REDACTED, SensitiveDataSanitizer.sanitize("field", "user@example.com ")); assertEquals(SensitiveDataSanitizer.REDACTED, SensitiveDataSanitizer.sanitize("field", " user@example.com ")); assertEquals(128, SensitiveDataSanitizer.truncate("x".repeat(200))!!.length) }

    @Test fun catalogLookupAndRegistrationFailClosed() {
        assertEquals(ErrorCatalog.ACCESS_DENIED, ErrorCatalog.require("ACCESS_DENIED"))
        assertThrows<IllegalStateException> { ErrorCatalog.require("UNKNOWN"); Unit }
        assertEquals(ErrorCatalog.ACCESS_DENIED, ErrorCatalog.byNumericCode(900201))
        assertNull(ErrorCatalog.byNumericCode(123456))
        assertFalse(ErrorCatalog.contains(null))
        val uncataloged = definition()
        assertFalse(ErrorCatalog.contains(uncataloged))
        assertFalse(ErrorCatalog.contains(uncataloged.copy(errorName = ErrorCatalog.ACCESS_DENIED.errorName)))
        assertFalse(ErrorCatalog.contains(uncataloged.copy(numericCode = ErrorCatalog.ACCESS_DENIED.numericCode)))
        val names = linkedMapOf<String, ErrorDefinition>()
        val codes = linkedMapOf<Int, ErrorDefinition>()
        ErrorCatalog.register(names, codes, ErrorCatalog.ACCESS_DENIED)
        assertThrows<ExceptionInInitializerError> { ErrorCatalog.register(names, codes, ErrorCatalog.ACCESS_DENIED); Unit }
        assertThrows<ExceptionInInitializerError> {
            ErrorCatalog.register(names, codes, uncataloged.copy(numericCode = 900201, errorName = "OTHER_ERROR")); Unit
        }
    }

    @Test fun errorDefinitionValidationCoversBoundaries() {
        val valid = definition()
        assertNotNull(valid)
        expectIllegal { definition(code = "") }
        expectIllegal { definition(numericCode = 99999) }
        expectIllegal { definition(numericCode = 1_000_000) }
        expectIllegal { definition(errorName = "bad") }
        expectIllegal { definition(errorName = "") }
        expectIllegal { definition(title = "") }
        expectIllegal { definition(title = "t".repeat(161)) }
        expectIllegal { definition(safeDetail = "") }
        expectIllegal { definition(safeDetail = "d".repeat(513)) }
        expectIllegal { definition(messageKey = "bad key!") }
        expectIllegal { definition(httpStatus = 399) }
        expectIllegal { definition(httpStatus = 600) }
        expectIllegal { definition(source = "s".repeat(81)) }
        expectIllegal { definition(owner = "o".repeat(121)) }
        expectIllegal { definition(runbook = "r".repeat(201)) }
        expectIllegal { definition(source = "") }
        expectIllegal { definition(owner = "") }
        expectIllegal { definition(runbook = "") }
        assertThrows<NullPointerException> { ErrorDefinition(null!!, 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL); Unit }
        assertThrows<NullPointerException> { ErrorDefinition("TEST", 999998, null!!, "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL); Unit }
        assertThrows<NullPointerException> { ErrorDefinition("TEST", 999998, "TEST_ERROR", null!!, "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL); Unit }
        assertThrows<NullPointerException> { ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", null!!, "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL); Unit }
        assertThrows<NullPointerException> { ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, null!!, "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL); Unit }
        assertThrows<NullPointerException> { ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", null!!, "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL); Unit }
        assertThrows<NullPointerException> { ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", null!!, ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL); Unit }
        assertThrows<NullPointerException> { ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", null!!, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL); Unit }
        assertThrows<NullPointerException> { ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, null!!, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL); Unit }
        assertThrows<NullPointerException> { ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, null!!, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL); Unit }
        assertThrows<NullPointerException> { ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, null!!, ErrorCategory.INTERNAL); Unit }
        assertThrows<NullPointerException> { ErrorDefinition("TEST", 999998, "TEST_ERROR", "Title", "detail", "test.detail", 500, "source", "owner", "runbook", ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, null!!); Unit }
        assertDoesNotThrow { definition(messageKey = null) }
        assertDoesNotThrow { definition(messageKey = "") }
    }

    @Test fun problemDetailsAndFactoryRejectInvalidValues() {
        expectIllegal { ProblemDetails("", "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", requestId, Instant.now(), requestId, null, emptyList()) }
        expectIllegal { ProblemDetails("type", "", 400, "detail", null, "CODE", 100000, "ERROR", "source", requestId, Instant.now(), requestId, null, emptyList()) }
        expectIllegal { ProblemDetails("type", "title", 399, "detail", null, "CODE", 100000, "ERROR", "source", requestId, Instant.now(), requestId, null, emptyList()) }
        expectIllegal { ProblemDetails("type", "title", 600, "detail", null, "CODE", 100000, "ERROR", "source", requestId, Instant.now(), requestId, null, emptyList()) }
        expectIllegal { ProblemDetails("type", "title", 400, "", null, "CODE", 100000, "ERROR", "source", requestId, Instant.now(), requestId, null, emptyList()) }
        expectIllegal { ProblemDetails("type", "title", 400, "detail", null, "", 100000, "ERROR", "source", requestId, Instant.now(), requestId, null, emptyList()) }
        expectIllegal { ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "", "source", requestId, Instant.now(), requestId, null, emptyList()) }
        expectIllegal { ProblemDetails("type", "title", 400, "detail", null, "CODE", 99_999, "ERROR", "source", requestId, Instant.now(), requestId, null, emptyList()) }
        expectIllegal { ProblemDetails("type", "title", 400, "detail", null, "CODE", 1_000_000, "ERROR", "source", requestId, Instant.now(), requestId, null, emptyList()) }
        expectIllegal { ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "", requestId, Instant.now(), requestId, null, emptyList()) }
        expectIllegal { ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "s".repeat(81), requestId, Instant.now(), requestId, null, emptyList()) }
        assertDoesNotThrow { ProblemDetails("type", "title", 400, "detail", null, "CODE", 999999, "ERROR", "source", requestId, Instant.now(), requestId, null, emptyList()) }
        expectIllegal { ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "", "source", requestId, Instant.now(), requestId, null, emptyList()) }
        expectIllegal { ProblemDetails("type", "title", 400, "d".repeat(513), null, "CODE", 100000, "ERROR", "source", requestId, Instant.now(), requestId, null, emptyList()) }
        expectIllegal { ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", requestId, Instant.now(), requestId, null, List(51) { ProblemDetails.Violation("field", "message", null, null) }) }
        expectIllegal { ProblemDetails.Violation("", "message", null, null) }
        expectIllegal { ProblemDetails.Violation("field", "", null, null) }
        expectIllegal { ProblemDetails.Violation("field", "message", "x".repeat(161), null) }
        assertDoesNotThrow { ProblemDetails.Violation("field", "message", "", null) }
        assertNotNull(ProblemDetailsFactory().create(GovernedException(ErrorCatalog.ACCESS_DENIED), requestId))
        assertNotNull(ProblemDetailsFactory().create(ErrorCatalog.ACCESS_DENIED, requestId, UUID.randomUUID(), "/resource", listOf(ProblemDetails.Violation("field", "bad", null, null))))
        assertNotNull(ProblemDetailsFactory().create(ErrorCatalog.ACCESS_DENIED, requestId, null, "/resource", null))
        expectIllegal { ProblemDetailsFactory().create(definition(), requestId) }
    }

    @Test fun problemDetailsTrustBoundaryNullsAndAccessorsAreExercised() {
        assertThrows<NullPointerException> { ProblemDetails(null!!, "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", requestId, Instant.now(), requestId, null, emptyList()); Unit }
        assertThrows<NullPointerException> { ProblemDetails("type", null!!, 400, "detail", null, "CODE", 100000, "ERROR", "source", requestId, Instant.now(), requestId, null, emptyList()); Unit }
        assertThrows<NullPointerException> { ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", null!!, Instant.now(), requestId, null, emptyList()); Unit }
        assertThrows<NullPointerException> { ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", requestId, null!!, requestId, null, emptyList()); Unit }
        assertThrows<NullPointerException> { ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", requestId, Instant.now(), null!!, null, emptyList()); Unit }
        val now = Instant.parse("2026-01-01T00:00:00Z")
        val details = ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", requestId, now, requestId, null, null)
        assertEquals("type", details.type()); assertEquals("title", details.title()); assertEquals(400, details.status()); assertEquals("detail", details.detail())
        assertNull(details.instance()); assertEquals("CODE", details.code()); assertEquals(100000, details.numericCode()); assertEquals("ERROR", details.errorName()); assertEquals("source", details.source())
        assertEquals(requestId, details.requestId()); assertEquals(now, details.timestamp()); assertEquals(requestId, details.correlationId()); assertNull(details.messageKey()); assertTrue(details.violations().isEmpty())
        val populated = ProblemDetails("type", "title", 422, "detail", "/institutions/1", "CODE", 100000, "ERROR", "source", requestId, now, requestId, "errors.validation", emptyList())
        assertEquals("/institutions/1", populated.instance()); assertEquals("errors.validation", populated.messageKey())
        val accessDenied = ErrorCatalog.ACCESS_DENIED
        assertEquals(ErrorSeverity.INFO, accessDenied.severity()); assertEquals(RetryPolicy.NEVER, accessDenied.retryPolicy())
        assertEquals(DisclosurePolicy.PUBLIC, accessDenied.disclosurePolicy()); assertEquals(ErrorLayer.SECURITY, accessDenied.layer()); assertEquals(ErrorCategory.BUSINESS_RULE, accessDenied.category())
        val withViolation = ProblemDetails("type", "title", 400, "detail", null, "CODE", 100000, "ERROR", "source", requestId, Instant.now(), requestId, null, listOf(ProblemDetails.Violation("field", "bad", null, null)))
        assertEquals(1, withViolation.violations().size)
        val violation = ProblemDetails.Violation("field", "message", "", "ok")
        assertEquals("field", violation.field()); assertEquals("message", violation.message()); assertEquals("", violation.messageKey()); assertEquals("ok", violation.rejectedValue())
        assertThrows<NullPointerException> { ProblemDetails.Violation(null!!, "message", null, null); Unit }
        assertThrows<NullPointerException> { ProblemDetails.Violation("field", null!!, null, null); Unit }
        expectIllegal { ProblemDetails.Violation("f".repeat(257), "message", null, null) }
        expectIllegal { ProblemDetails.Violation("field", "m".repeat(513), null, null) }
    }

    @Test fun problemDetailsStructuralEqualityWithViolations() {
        val now = Instant.parse("2026-01-01T00:00:00Z")
        val first = ProblemDetails("type", "title", 422, "detail", "/path", "VALIDATION_ERROR", 900303, "VALIDATION_FAILED", "gateway", requestId, now, requestId, "errors.validation", listOf(ProblemDetails.Violation("email", "invalid", "errors.email", "user@example.com")))
        val second = ProblemDetails("type", "title", 422, "detail", "/path", "VALIDATION_ERROR", 900303, "VALIDATION_FAILED", "gateway", requestId, now, requestId, "errors.validation", listOf(ProblemDetails.Violation("email", "invalid", "errors.email", "user@example.com")))
        assertEquals(first, second)
        assertEquals(first.hashCode(), second.hashCode())
        val base = ProblemDetails.Violation("email", "invalid", "errors.email", "ok")
        assertEquals(base, base)
        assertNotEquals(base, "not-a-violation")
        assertNotEquals(base, ProblemDetails.Violation("other", "invalid", "errors.email", "ok"))
        assertNotEquals(base, ProblemDetails.Violation("email", "other", "errors.email", "ok"))
        assertNotEquals(base, ProblemDetails.Violation("email", "invalid", "errors.other", "ok"))
        assertNotEquals(base, ProblemDetails.Violation("email", "invalid", "errors.email", "other"))
        val nullable = ProblemDetails.Violation("email", "invalid", null, null)
        assertEquals(nullable.hashCode(), ProblemDetails.Violation("email", "invalid", null, null).hashCode())
    }

    @Test fun optionalInputsAreBoundedAndRedacted() {
        assertTrue(ErrorDiagnostics.empty().values.isEmpty())
        assertThrows<NullPointerException> { ErrorDiagnostics.of(null!!); Unit }
        expectIllegal { ErrorDiagnostics.of(mapOf("bad key" to "value")) }
        assertThrows<NullPointerException> { ErrorDiagnostics.of(mapOf("key" to null!!)); Unit }
        assertEquals("unknown", ErrorTelemetry.metricLabels(ErrorCatalog.ACCESS_DENIED, null)["service"])
        assertEquals("unknown", ErrorTelemetry.traceAttributes(ErrorCatalog.ACCESS_DENIED, "")["error.operation"])
        assertEquals(80, ErrorTelemetry.metricLabels(ErrorCatalog.ACCESS_DENIED, "s".repeat(100))["service"]!!.length)
        assertEquals(120, ErrorTelemetry.traceAttributes(ErrorCatalog.ACCESS_DENIED, "o".repeat(200))["error.operation"]!!.length)
        assertEquals("person@example.test with text", SensitiveDataSanitizer.sanitize("field", "person@example.test with text"))
        assertNull(SensitiveDataSanitizer.truncate(null))
        assertEquals("short", SensitiveDataSanitizer.truncate("short"))
        val nullKey = hashMapOf<String?, String?>(null to "value")
        expectIllegal { ErrorDiagnostics.of(nullKey as Map<String, String>) }
    }

    private fun definition(
        code: String = "TEST",
        numericCode: Int = 999998,
        errorName: String = "TEST_ERROR",
        title: String = "Title",
        safeDetail: String = "detail",
        messageKey: String? = "test.detail",
        httpStatus: Int = 500,
        source: String = "source",
        owner: String = "owner",
        runbook: String = "runbook",
    ) = ErrorDefinition(code, numericCode, errorName, title, safeDetail, messageKey, httpStatus, source, owner, runbook, ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN, ErrorCategory.INTERNAL)

    private fun expectIllegal(action: () -> Any?) = assertThrows<IllegalArgumentException> { action(); Unit }
}
