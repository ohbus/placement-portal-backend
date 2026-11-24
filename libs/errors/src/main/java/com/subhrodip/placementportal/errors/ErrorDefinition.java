package com.subhrodip.placementportal.errors;

import java.util.Objects;
import java.util.regex.Pattern;

/** Immutable, catalog-shaped identity for an error exposed by the platform. */
public record ErrorDefinition(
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

    private static final Pattern ERROR_NAME = Pattern.compile("[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)*");
    private static final Pattern MESSAGE_KEY = Pattern.compile("[a-z][a-z0-9]*(?:[.-][a-z0-9]+)*");

    public ErrorDefinition {
        code = required(code, "code");
        numericCode = validNumericCode(numericCode);
        errorName = required(errorName, "errorName");
        if (!ERROR_NAME.matcher(errorName).matches()) {
            throw new IllegalArgumentException("errorName must be SCREAMING_SNAKE_CASE");
        }
        title = boundedRequired(title, "title", 160);
        safeDetail = boundedRequired(safeDetail, "safeDetail", 512);
        if (messageKey != null && (!messageKey.isBlank() && !MESSAGE_KEY.matcher(messageKey).matches())) {
            throw new IllegalArgumentException("messageKey has an invalid format");
        }
        if (httpStatus < 400 || httpStatus > 599) {
            throw new IllegalArgumentException("httpStatus must be a 4xx or 5xx status");
        }
        source = boundedRequired(source, "source", 80);
        owner = boundedRequired(owner, "owner", 120);
        runbook = boundedRequired(runbook, "runbook", 200);
        severity = Objects.requireNonNull(severity, "severity");
        retryPolicy = Objects.requireNonNull(retryPolicy, "retryPolicy");
        disclosurePolicy = Objects.requireNonNull(disclosurePolicy, "disclosurePolicy");
        layer = Objects.requireNonNull(layer, "layer");
        category = Objects.requireNonNull(category, "category");
    }

    private static int validNumericCode(int value) {
        if (value < 100_000 || value > 999_999) {
            throw new IllegalArgumentException("numericCode must be a six-digit value");
        }
        return value;
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.trim();
    }

    private static String boundedRequired(String value, String name, int maxLength) {
        value = required(value, name);
        if (value.length() > maxLength) {
            throw new IllegalArgumentException(name + " is too long");
        }
        return value;
    }
}
