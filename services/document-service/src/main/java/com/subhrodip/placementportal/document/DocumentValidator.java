package com.subhrodip.placementportal.document;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;

final class DocumentValidator {
    private static final int MAX_BYTES = 10 * 1024 * 1024;
    private static final Set<String> ALLOWED_TYPES = Set.of("application/pdf", "image/jpeg", "image/png");

    private DocumentValidator() {
    }

    static void validate(String idempotencyKey, DocumentUploadCommand command) {
        if (idempotencyKey == null || idempotencyKey.length() < 8 || idempotencyKey.length() > 128
                || command == null || command.institutionId() == null || command.ownerReference() == null
                || command.ownerReference().isBlank() || command.filename() == null || command.filename().isBlank()
                || command.content() == null || command.content().length == 0 || command.content().length > MAX_BYTES
                || command.contentType() == null || !ALLOWED_TYPES.contains(command.contentType().toLowerCase(Locale.ROOT))
                || command.checksumSha256() == null || !command.checksumSha256().matches("[0-9a-fA-F]{64}")) {
            throw new DocumentException(DocumentException.Code.INVALID_REQUEST);
        }
        if (!sha256(command.content()).equalsIgnoreCase(command.checksumSha256())) {
            throw new DocumentException(DocumentException.Code.CHECKSUM_MISMATCH);
        }
    }

    static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    static String intentHash(DocumentUploadCommand command) {
        return sha256((command.ownerReference() + "\n" + command.filename() + "\n"
                + command.contentType() + "\n" + sha256(command.content())).getBytes(StandardCharsets.UTF_8));
    }
}
