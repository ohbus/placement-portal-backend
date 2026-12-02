package com.subhrodip.placementportal.communication;

import java.util.HashSet;
import java.util.Set;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Pattern;

final class NoticeValidator {
    private static final String TRACEPARENT = "^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$";
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern PHONE = Pattern.compile("^\\+?[1-9][0-9]{7,14}$");

    private NoticeValidator() {
    }

    static void validate(String idempotencyKey, String correlationId, NoticeCommand command) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 128
                || correlationId == null || correlationId.isBlank() || command == null
                || command.institutionId() == null || blank(command.templateName())
                || command.templateVersion() < 1 || blank(command.audience()) || blank(command.subject())
                || blank(command.body()) || command.subject().length() > 240
                || command.body().length() > 100_000 || command.recipients() == null
                || command.recipients().isEmpty() || command.recipients().size() > 10_000) {
            throw new NoticeException(NoticeException.Code.INVALID_REQUEST);
        }
        Set<String> deduplicationKeys = new HashSet<>();
        for (RecipientCommand recipient : command.recipients()) {
            if (recipient == null || blank(recipient.subjectReference()) || recipient.channel() == null
                    || blank(recipient.destination()) || recipient.destination().length() > 320
                    || !validDestination(recipient)) {
                throw new NoticeException(NoticeException.Code.INVALID_REQUEST);
            }
            String key = recipient.subjectReference() + "|" + recipient.channel() + "|"
                    + recipient.destination().toLowerCase();
            if (!deduplicationKeys.add(key)) {
                throw new NoticeException(NoticeException.Code.INVALID_REQUEST);
            }
        }
    }

    static void validateTraceparent(String traceparent) {
        if (traceparent != null && !traceparent.isBlank() && !traceparent.matches(TRACEPARENT)) {
            throw new NoticeException(NoticeException.Code.INVALID_REQUEST);
        }
    }

    private static boolean validDestination(RecipientCommand recipient) {
        return switch (recipient.channel()) {
            case EMAIL -> EMAIL.matcher(recipient.destination()).matches();
            case SMS -> PHONE.matcher(recipient.destination()).matches();
        };
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    static String fingerprint(NoticeCommand command) {
        String material = command.institutionId() + "|" + command.templateName() + "|"
                + command.templateVersion() + "|" + command.audience() + "|" + command.subject() + "|"
                + command.body() + "|" + command.recipients();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required", exception);
        }
    }
}
