package com.subhrodip.placementportal.errors;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** RFC 9457-compatible immutable DTO with stable machine-readable error identity. */
public record ProblemDetails(
        String type,
        String title,
        int status,
        String detail,
        String instance,
        String code,
        int numericCode,
        String errorName,
        String source,
        UUID requestId,
        Instant timestamp,
        UUID correlationId,
        String messageKey,
        List<Violation> violations) {

    public ProblemDetails {
        type = required(type, "type");
        title = required(title, "title");
        detail = bounded(required(detail, "detail"), 512, "detail");
        code = required(code, "code");
        errorName = required(errorName, "errorName");
        source = bounded(required(source, "source"), 80, "source");
        if (status < 400 || status > 599) {
            throw new IllegalArgumentException("status must be a 4xx or 5xx status");
        }
        if (numericCode < 100_000 || numericCode > 999_999) {
            throw new IllegalArgumentException("numericCode must be a six-digit value");
        }
        requestId = Objects.requireNonNull(requestId, "requestId");
        timestamp = Objects.requireNonNull(timestamp, "timestamp");
        correlationId = Objects.requireNonNull(correlationId, "correlationId");
        violations = violations == null ? List.of() : List.copyOf(violations);
        if (violations.size() > 50) {
            throw new IllegalArgumentException("violations are limited to 50 entries");
        }
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.trim();
    }

    private static String bounded(String value, int max, String name) {
        if (value.length() > max) {
            throw new IllegalArgumentException(name + " is too long");
        }
        return value;
    }

    public record Violation(String field, String message, String messageKey, String rejectedValue) {
        public Violation {
            field = bounded(required(field, "field"), 256, "field");
            message = bounded(required(message, "message"), 512, "message");
            if (messageKey != null) {
                messageKey = bounded(messageKey.trim(), 160, "messageKey");
            }
            rejectedValue = SensitiveDataSanitizer.sanitize(field, rejectedValue);
        }

        private static String required(String value, String name) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(name + " is required");
            }
            return value.trim();
        }

        private static String bounded(String value, int max, String name) {
            if (value.length() > max) {
                throw new IllegalArgumentException(name + " is too long");
            }
            return value;
        }
    }
}
