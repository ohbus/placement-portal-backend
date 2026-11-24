package com.subhrodip.placementportal.errors;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Bounded, sanitized operational context; never serialized into a public problem by default. */
public final class ErrorDiagnostics {
    private static final int MAX_ENTRIES = 8;
    private static final Pattern KEY = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,63}");
    private final Map<String, String> values;

    private ErrorDiagnostics(Map<String, String> values) {
        this.values = Collections.unmodifiableMap(values);
    }

    public static ErrorDiagnostics empty() {
        return new ErrorDiagnostics(Map.of());
    }

    public static ErrorDiagnostics of(Map<String, String> input) {
        Objects.requireNonNull(input, "input");
        if (input.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("diagnostics are limited to " + MAX_ENTRIES + " entries");
        }
        Map<String, String> sanitized = new LinkedHashMap<>();
        input.forEach((key, value) -> {
            if (key == null || !KEY.matcher(key).matches()) {
                throw new IllegalArgumentException("diagnostic key has an invalid format");
            }
            sanitized.put(key, SensitiveDataSanitizer.sanitize(key, Objects.requireNonNull(value, "diagnostic value")));
        });
        return new ErrorDiagnostics(sanitized);
    }

    public Map<String, String> values() {
        return values;
    }
}
