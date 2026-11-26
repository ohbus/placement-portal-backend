package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.ErrorDefinition;
import com.subhrodip.placementportal.errors.RetryPolicy;
import io.micronaut.http.HttpStatus;

/** Service-facing aliases for shared catalog-backed error definitions. */
public enum PlatformError {
    INVALID_TOKEN(ErrorCatalog.INVALID_TOKEN),
    INVALID_REQUEST(ErrorCatalog.MALFORMED_REQUEST),
    PAGINATION_INVALID(ErrorCatalog.PAGINATION_INVALID),
    INVALID_CURSOR(ErrorCatalog.PAGINATION_INVALID),
    IDEMPOTENCY_KEY_INVALID(ErrorCatalog.IDEMPOTENCY_KEY_INVALID),
    IDEMPOTENCY_CONFLICT(ErrorCatalog.IDEMPOTENCY_CONFLICT),
    AUTHORIZATION_DENIED(ErrorCatalog.ACCESS_DENIED),
    MFA_REQUIRED(ErrorCatalog.MFA_REQUIRED),
    ACCESS_REASON_REQUIRED(ErrorCatalog.REASON_REQUIRED),
    INSTITUTION_NOT_FOUND(ErrorCatalog.INSTITUTION_NOT_FOUND),
    INSTITUTION_INACTIVE(ErrorCatalog.INACTIVE_AUTHORITY),
    TOPOLOGY_RELATIONSHIP_INVALID(ErrorCatalog.INVALID_RELATIONSHIP),
    RESOURCE_HIDDEN(ErrorCatalog.RESOURCE_HIDDEN),
    TOPOLOGY_SCOPE_DENIED(ErrorCatalog.RESOURCE_HIDDEN),
    TOPOLOGY_CONFLICT(ErrorCatalog.IDEMPOTENCY_CONFLICT),
    DATABASE_UNAVAILABLE(ErrorCatalog.DATABASE_UNAVAILABLE),
    OUTBOX_PUBLISH_FAILED(ErrorCatalog.OUTBOX_PUBLISH_FAILED),
    UNEXPECTED_INTERNAL_ERROR(ErrorCatalog.UNEXPECTED_INTERNAL_ERROR);

    private final ErrorDefinition definition;

    PlatformError(ErrorDefinition definition) {
        this.definition = definition;
    }

    public ErrorDefinition definition() { return definition; }
    public String code() { return definition.code(); }
    public int numericCode() { return definition.numericCode(); }
    public HttpStatus status() { return HttpStatus.valueOf(definition.httpStatus()); }
    public String detail() { return definition.safeDetail(); }
    public boolean retryable() { return definition.retryPolicy() != RetryPolicy.NEVER; }
}
