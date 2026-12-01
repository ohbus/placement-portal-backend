package com.subhrodip.placementportal.errors;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Static catalog; request handling never parses the YAML contract. */
public final class ErrorCatalog {
    public static final ErrorDefinition AUTHENTICATION_REQUIRED = define(
            "AUTHENTICATION_ERROR", 900101, "AUTHENTICATION_REQUIRED", "Authentication required",
            "Authentication is required to access this resource.", "errors.authentication.required", 401,
            ErrorSeverity.INFO, RetryPolicy.REAUTHENTICATE, DisclosurePolicy.PUBLIC, ErrorLayer.SECURITY,
            ErrorCategory.MISSING);
    public static final ErrorDefinition INVALID_TOKEN = define(
            "AUTHENTICATION_ERROR", 900102, "INVALID_TOKEN", "Invalid authentication",
            "The authentication token is invalid or expired.", "errors.authentication.invalid-token", 401,
            ErrorSeverity.INFO, RetryPolicy.REAUTHENTICATE, DisclosurePolicy.INTERNAL_REDACTED, ErrorLayer.SECURITY,
            ErrorCategory.VALIDATION);
    public static final ErrorDefinition ACCESS_DENIED = define(
            "AUTHORIZATION_ERROR", 900201, "ACCESS_DENIED", "Access denied",
            "You do not have permission to perform this operation.", "errors.authorization.denied", 403,
            ErrorSeverity.INFO, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.SECURITY,
            ErrorCategory.BUSINESS_RULE);
    public static final ErrorDefinition RESOURCE_HIDDEN = define(
            "NOT_FOUND", 900202, "RESOURCE_HIDDEN", "Resource not found",
            "The requested resource was not found.", "errors.resource.hidden", 404,
            ErrorSeverity.INFO, RetryPolicy.NEVER, DisclosurePolicy.RESOURCE_HIDDEN_WHEN_UNAUTHORIZED, ErrorLayer.SECURITY,
            ErrorCategory.MISSING);
    public static final ErrorDefinition TENANT_CONTEXT_REQUIRED = define(
            "AUTHORIZATION_ERROR", 900203, "TENANT_CONTEXT_REQUIRED", "Tenant context required",
            "An institution scope is required for this operation.", "errors.authorization.tenant-required", 400,
            ErrorSeverity.INFO, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.INTERFACE,
            ErrorCategory.VALIDATION);
    public static final ErrorDefinition MFA_REQUIRED = define(
            "AUTHORIZATION_ERROR", 900204, "MFA_REQUIRED", "MFA required",
            "Recent multi-factor authentication is required for this operation.", "errors.authorization.mfa-required", 403,
            ErrorSeverity.INFO, RetryPolicy.REAUTHENTICATE, DisclosurePolicy.PUBLIC, ErrorLayer.SECURITY,
            ErrorCategory.BUSINESS_RULE);
    public static final ErrorDefinition API_VERSION_UNSUPPORTED = define(
            "NOT_FOUND", 900301, "API_VERSION_UNSUPPORTED", "Unsupported API version",
            "The requested API version is not supported.", "errors.api.version-unsupported", 404,
            ErrorSeverity.INFO, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.INTERFACE,
            ErrorCategory.MISSING);
    public static final ErrorDefinition MALFORMED_REQUEST = define(
            "MALFORMED_REQUEST", 900302, "MALFORMED_REQUEST", "Malformed request",
            "The request could not be read.", "errors.request.malformed", 400,
            ErrorSeverity.INFO, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.INTERFACE,
            ErrorCategory.VALIDATION);
    public static final ErrorDefinition VALIDATION_FAILED = define(
            "VALIDATION_ERROR", 900303, "VALIDATION_FAILED", "Validation failed",
            "One or more request values are invalid.", "errors.request.validation", 422,
            ErrorSeverity.INFO, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.INTERFACE,
            ErrorCategory.VALIDATION);
    public static final ErrorDefinition PAGINATION_INVALID = define(
            "VALIDATION_ERROR", 900304, "PAGINATION_INVALID", "Invalid pagination",
            "The pagination limit or cursor is invalid.", "errors.pagination.invalid", 422,
            ErrorSeverity.INFO, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.INTERFACE,
            ErrorCategory.VALIDATION);
    public static final ErrorDefinition IDEMPOTENCY_KEY_INVALID = define(
            "VALIDATION_ERROR", 900305, "IDEMPOTENCY_KEY_INVALID", "Invalid idempotency key",
            "The idempotency key is invalid.", "errors.idempotency.key-invalid", 400,
            ErrorSeverity.INFO, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.INTERFACE,
            ErrorCategory.VALIDATION);
    public static final ErrorDefinition IDEMPOTENCY_CONFLICT = define(
            "STATE_CONFLICT", 900306, "IDEMPOTENCY_CONFLICT", "Idempotency conflict",
            "The idempotency key was already used with a different request.", "errors.idempotency.conflict", 409,
            ErrorSeverity.WARN, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.APPLICATION,
            ErrorCategory.CONFLICT);
    public static final ErrorDefinition INSTITUTION_NOT_FOUND = define(
            "NOT_FOUND", 900401, "INSTITUTION_NOT_FOUND", "Institution not found",
            "The requested institution was not found.", "errors.institution.not-found", 404,
            ErrorSeverity.INFO, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.APPLICATION,
            ErrorCategory.MISSING);
    public static final ErrorDefinition INACTIVE_AUTHORITY = define(
            "STATE_CONFLICT", 900402, "INACTIVE_AUTHORITY", "Inactive authority",
            "The institution authority is inactive.", "errors.institution.inactive", 409,
            ErrorSeverity.INFO, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN,
            ErrorCategory.STATE);
    public static final ErrorDefinition INVALID_RELATIONSHIP = define(
            "BUSINESS_RULE_VIOLATION", 900403, "INVALID_RELATIONSHIP", "Invalid relationship",
            "The requested institution relationship is invalid.", "errors.institution.relationship-invalid", 422,
            ErrorSeverity.INFO, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.DOMAIN,
            ErrorCategory.BUSINESS_RULE);
    public static final ErrorDefinition REASON_REQUIRED = define(
            "VALIDATION_ERROR", 900404, "REASON_REQUIRED", "Reason required",
            "A mutation reason is required for this operation.", "errors.authorization.reason-required", 422,
            ErrorSeverity.INFO, RetryPolicy.NEVER, DisclosurePolicy.PUBLIC, ErrorLayer.SECURITY,
            ErrorCategory.VALIDATION);
    public static final ErrorDefinition DEPENDENCY_UNAVAILABLE = define(
            "AVAILABILITY_ERROR", 900501, "DEPENDENCY_UNAVAILABLE", "Dependency unavailable",
            "A required dependency is temporarily unavailable.", "errors.dependency.unavailable", 503,
            "placement-platform", "platform-access", "docs/operations/runbooks/errors/dependency-unavailable.md",
            ErrorSeverity.ERROR, RetryPolicy.RETRY_AFTER, DisclosurePolicy.INTERNAL_REDACTED, ErrorLayer.INTEGRATION,
            ErrorCategory.AVAILABILITY);
    public static final ErrorDefinition OUTBOX_PUBLISH_FAILED = define(
            "COMMUNICATION_ERROR", 900502, "OUTBOX_PUBLISH_FAILED", "Event publication failed",
            "An event could not be published and will be retried.", "errors.outbox.publish-failed", 503,
            "placement-platform", "platform-access", "docs/operations/runbooks/errors/outbox-publish-failed.md",
            ErrorSeverity.ERROR, RetryPolicy.RETRY_AFTER, DisclosurePolicy.INTERNAL_REDACTED, ErrorLayer.MESSAGING,
            ErrorCategory.COMMUNICATION);
    public static final ErrorDefinition EVENT_CORRUPT = define(
            "DATA_CONSISTENCY_ERROR", 900503, "EVENT_CORRUPT", "Event rejected",
            "The event could not be processed.", "errors.event.corrupt", 500,
            "placement-platform", "platform-access", "docs/operations/runbooks/errors/event-corrupt.md",
            ErrorSeverity.CRITICAL, RetryPolicy.NEVER, DisclosurePolicy.INTERNAL_REDACTED, ErrorLayer.MESSAGING,
            ErrorCategory.DATA_CONSISTENCY);
    public static final ErrorDefinition DUPLICATE_EVENT = define(
            "STATE_CONFLICT", 900504, "DUPLICATE_EVENT", "Duplicate event",
            "The event has already been processed.", "errors.event.duplicate", 409,
            ErrorSeverity.INFO, RetryPolicy.NEVER, DisclosurePolicy.INTERNAL_REDACTED, ErrorLayer.MESSAGING,
            ErrorCategory.CONFLICT);
    public static final ErrorDefinition RETRY_EXHAUSTED = define(
            "AVAILABILITY_ERROR", 900505, "RETRY_EXHAUSTED", "Retry limit reached",
            "Processing was stopped after the retry limit was reached.", "errors.retry.exhausted", 503,
            "placement-platform", "platform-access", "docs/operations/runbooks/errors/retry-exhausted.md",
            ErrorSeverity.ERROR, RetryPolicy.NEVER, DisclosurePolicy.INTERNAL_REDACTED, ErrorLayer.MESSAGING,
            ErrorCategory.AVAILABILITY);
    public static final ErrorDefinition DATABASE_UNAVAILABLE = define(
            "AVAILABILITY_ERROR", 900506, "DATABASE_UNAVAILABLE", "Database unavailable",
            "The data store is temporarily unavailable.", "errors.database.unavailable", 503,
            "placement-platform", "platform-access", "docs/operations/runbooks/errors/database-unavailable.md",
            ErrorSeverity.CRITICAL, RetryPolicy.RETRY_AFTER, DisclosurePolicy.INTERNAL_REDACTED, ErrorLayer.PERSISTENCE,
            ErrorCategory.AVAILABILITY);
    public static final ErrorDefinition RATE_LIMIT_EXCEEDED = define(
            "RATE_LIMIT_EXCEEDED", 900507, "RATE_LIMIT_EXCEEDED", "Rate limit exceeded",
            "Too many requests were received; retry after the indicated delay.", "errors.rate-limit.exceeded", 429,
            "placement-platform", "gateway", "docs/operations/runbooks/errors/rate_limit_exceeded.md",
            ErrorSeverity.WARN, RetryPolicy.RETRY_AFTER, DisclosurePolicy.PUBLIC, ErrorLayer.INTERFACE,
            ErrorCategory.AVAILABILITY);
    public static final ErrorDefinition UNEXPECTED_INTERNAL_ERROR = define(
            "INTERNAL_ERROR", 900901, "UNEXPECTED_INTERNAL_ERROR", "Internal error",
            "The operation could not be completed.", "errors.internal.unexpected", 500,
            "placement-platform", "platform-access", "docs/operations/runbooks/errors/unexpected-internal-error.md",
            ErrorSeverity.CRITICAL, RetryPolicy.NEVER, DisclosurePolicy.INTERNAL_REDACTED, ErrorLayer.SHARED_RUNTIME,
            ErrorCategory.INTERNAL);

    private static final Map<String, ErrorDefinition> BY_NAME;
    private static final Map<Integer, ErrorDefinition> BY_NUMERIC_CODE;

    static {
        Map<String, ErrorDefinition> byName = new LinkedHashMap<>();
        Map<Integer, ErrorDefinition> byNumericCode = new LinkedHashMap<>();
        for (var definition : new ErrorDefinition[]{
                AUTHENTICATION_REQUIRED, INVALID_TOKEN, ACCESS_DENIED, RESOURCE_HIDDEN, TENANT_CONTEXT_REQUIRED,
                MFA_REQUIRED, API_VERSION_UNSUPPORTED, MALFORMED_REQUEST, VALIDATION_FAILED, PAGINATION_INVALID,
                IDEMPOTENCY_KEY_INVALID, IDEMPOTENCY_CONFLICT, INSTITUTION_NOT_FOUND, INACTIVE_AUTHORITY,
                INVALID_RELATIONSHIP, REASON_REQUIRED, DEPENDENCY_UNAVAILABLE, OUTBOX_PUBLISH_FAILED, EVENT_CORRUPT,
                DUPLICATE_EVENT, RETRY_EXHAUSTED, DATABASE_UNAVAILABLE, RATE_LIMIT_EXCEEDED,
                UNEXPECTED_INTERNAL_ERROR}) {
            register(byName, byNumericCode, definition);
        }
        BY_NAME = Collections.unmodifiableMap(byName);
        BY_NUMERIC_CODE = Collections.unmodifiableMap(byNumericCode);
    }

    private ErrorCatalog() {
    }

    public static ErrorDefinition require(String errorName) {
        return Objects.requireNonNull(BY_NAME.get(errorName), "unknown errorName: " + errorName);
    }

    public static ErrorDefinition byNumericCode(int numericCode) {
        return BY_NUMERIC_CODE.get(numericCode);
    }

    public static boolean contains(ErrorDefinition definition) {
        if (definition == null) {
            return false;
        }
        boolean nameMatches = definition.equals(BY_NAME.get(definition.errorName()));
        boolean numericCodeMatches = definition.equals(BY_NUMERIC_CODE.get(definition.numericCode()));
        return nameMatches & numericCodeMatches;
    }

    public static Collection<ErrorDefinition> all() {
        return BY_NAME.values();
    }

    static void register(
            Map<String, ErrorDefinition> byName,
            Map<Integer, ErrorDefinition> byNumericCode,
            ErrorDefinition definition) {
        if (byName.containsKey(definition.errorName())) {
            throw new ExceptionInInitializerError("duplicate error catalog identity");
        }
        if (byNumericCode.containsKey(definition.numericCode())) {
            throw new ExceptionInInitializerError("duplicate error catalog identity");
        }
        byName.put(definition.errorName(), definition);
        byNumericCode.put(definition.numericCode(), definition);
    }

    private static ErrorDefinition define(
            String code,
            int numericCode,
            String errorName,
            String title,
            String safeDetail,
            String messageKey,
            int httpStatus,
            ErrorSeverity severity,
            RetryPolicy retryPolicy,
            DisclosurePolicy disclosurePolicy,
            ErrorLayer layer,
            ErrorCategory category) {
        return define(code, numericCode, errorName, title, safeDetail, messageKey, httpStatus,
                "placement-platform", "platform-access", "docs/error-handling.md", severity, retryPolicy,
                disclosurePolicy, layer, category);
    }

    private static ErrorDefinition define(
            String code,
            int numericCode,
            String errorName,
            String title,
            String safeDetail,
            String messageKey,
            int httpStatus,
            String source,
            String owner,
            String runbook,
            ErrorSeverity severity,
            RetryPolicy retryPolicy,
            DisclosurePolicy disclosurePolicy,
            ErrorLayer layer,
            ErrorCategory category) {
        return new ErrorDefinition(
                code, numericCode, errorName, title, safeDetail, messageKey, httpStatus,
                source, owner, runbook,
                severity, retryPolicy, disclosurePolicy, layer, category);
    }
}
