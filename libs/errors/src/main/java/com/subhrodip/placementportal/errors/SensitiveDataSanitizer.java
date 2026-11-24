package com.subhrodip.placementportal.errors;

import java.util.Locale;

public final class SensitiveDataSanitizer {
    public static final String REDACTED = "[REDACTED]";
    private static final int MAX_LENGTH = 128;

    private SensitiveDataSanitizer() {
    }

    public static String sanitize(String field, String value) {
        if (value == null) {
            return null;
        }
        String normalizedField = field == null ? "" : field.toLowerCase(Locale.ROOT);
        if (isSensitiveField(normalizedField) || value.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return REDACTED;
        }
        int emailAt = value.indexOf('@');
        if (emailAt > 0 && emailAt < value.length() - 1 && !value.substring(emailAt + 1).contains(" ")) {
            return REDACTED;
        }
        return truncate(value.trim());
    }

    public static String truncate(String value) {
        if (value == null || value.length() <= MAX_LENGTH) {
            return value;
        }
        return value.substring(0, MAX_LENGTH - 1) + "…";
    }

    private static boolean isSensitiveField(String field) {
        return field.contains("password") || field.contains("token") || field.contains("secret")
                || field.contains("authorization") || field.contains("cookie") || field.endsWith("key")
                || field.contains("credential") || field.contains("stack") || field.contains("cause")
                || field.equals("message") || field.contains("sql");
    }
}
