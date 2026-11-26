package com.subhrodip.placementportal.access;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpResponse;

import java.util.UUID;
import java.util.regex.Pattern;

final class PlatformContextValidator {
    private static final Pattern TRACEPARENT = Pattern.compile(
            "00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}");

    private PlatformContextValidator() {
    }

    static Validation validate(String correlationValue, String traceparent) {
        UUID correlationId = parseCorrelation(correlationValue);
        return new Validation(correlationId, validTraceparent(traceparent));
    }

    static UUID parseCorrelation(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            UUID correlationId = UUID.fromString(value);
            return correlationId.toString().equalsIgnoreCase(value) ? correlationId : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    static MutableHttpResponse<?> malformed(Validation context) {
        return HttpResponse.badRequest()
                .contentType("application/problem+json")
                .body(PlatformProblemDetails.of(PlatformError.INVALID_REQUEST, context.correlationId()));
    }

    static boolean validTraceparent(String value) {
        if (value == null || !TRACEPARENT.matcher(value).matches()) {
            return false;
        }
        String[] parts = value.split("-");
        if ("ff".equals(parts[0]) || isAllZero(parts[1]) || isAllZero(parts[2])) {
            return false;
        }
        return !"00".equals(parts[0]) || parts.length == 4;
    }

    private static boolean isAllZero(String value) {
        return value.chars().allMatch(character -> character == '0');
    }

    record Validation(UUID correlationId, boolean traceparentValid) {
        boolean valid() {
            return correlationId != null && traceparentValid;
        }
    }
}
