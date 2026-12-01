package com.subhrodip.placementportal.admissions;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.ErrorDefinition;
import io.micronaut.http.HttpStatus;

enum AdmissionError {
    INVALID_REQUEST(ErrorCatalog.VALIDATION_FAILED),
    ACCESS_DENIED(ErrorCatalog.ACCESS_DENIED),
    RESOURCE_HIDDEN(ErrorCatalog.RESOURCE_HIDDEN),
    MFA_REQUIRED(ErrorCatalog.MFA_REQUIRED),
    REASON_REQUIRED(ErrorCatalog.REASON_REQUIRED),
    IDEMPOTENCY_KEY_INVALID(ErrorCatalog.IDEMPOTENCY_KEY_INVALID),
    IDEMPOTENCY_CONFLICT(ErrorCatalog.IDEMPOTENCY_CONFLICT),
    DATABASE_UNAVAILABLE(ErrorCatalog.DATABASE_UNAVAILABLE),
    UNEXPECTED(ErrorCatalog.UNEXPECTED_INTERNAL_ERROR);

    private final ErrorDefinition definition;

    AdmissionError(ErrorDefinition definition) {
        this.definition = definition;
    }

    ErrorDefinition definition() {
        return definition;
    }

    HttpStatus status() {
        return HttpStatus.valueOf(definition.httpStatus());
    }
}
