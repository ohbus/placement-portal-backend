package com.subhrodip.placementportal.audit.privacy;

import io.micronaut.http.HttpStatus;

final class PrivacyRuntimeException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final HttpStatus status;
    private final String code;

    PrivacyRuntimeException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    HttpStatus status() {
        return status;
    }

    String code() {
        return code;
    }
}
