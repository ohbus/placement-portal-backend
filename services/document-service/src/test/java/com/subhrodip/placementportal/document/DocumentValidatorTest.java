package com.subhrodip.placementportal.document;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class DocumentValidatorTest {
    @Test
    void acceptsMatchingSha256() {
        byte[] content = "synthetic-pdf".getBytes(StandardCharsets.UTF_8);
        DocumentUploadCommand command = new DocumentUploadCommand(UUID.randomUUID(), "app-1", "proof.pdf",
                "application/pdf", DocumentValidator.sha256(content), content);

        DocumentValidator.validate("document-key-1", command);

        assertEquals(64, DocumentValidator.intentHash(command).length());
    }

    @Test
    void rejectsChecksumMismatch() {
        byte[] content = "synthetic-pdf".getBytes(StandardCharsets.UTF_8);
        DocumentUploadCommand command = new DocumentUploadCommand(UUID.randomUUID(), "app-1", "proof.pdf",
                "application/pdf", "0".repeat(64), content);

        assertEquals(DocumentException.Code.CHECKSUM_MISMATCH,
                assertThrows(DocumentException.class, () -> DocumentValidator.validate("document-key-1", command)).code());
    }

    @Test
    void rejectsMalformedUploadMetadata() {
        byte[] content = "synthetic-pdf".getBytes(StandardCharsets.UTF_8);
        String checksum = DocumentValidator.sha256(content);
        List<DocumentUploadCommand> invalid = List.of(
                new DocumentUploadCommand(UUID.randomUUID(), "app", "proof.pdf", "application/pdf", checksum, null),
                new DocumentUploadCommand(null, "app", "proof.pdf", "application/pdf", checksum, content),
                new DocumentUploadCommand(UUID.randomUUID(), "", "proof.pdf", "application/pdf", checksum, content),
                new DocumentUploadCommand(UUID.randomUUID(), "app", "", "application/pdf", checksum, content),
                new DocumentUploadCommand(UUID.randomUUID(), "app", "proof.pdf", null, checksum, content),
                new DocumentUploadCommand(UUID.randomUUID(), "app", "proof.pdf", "application/pdf", checksum, new byte[0]),
                new DocumentUploadCommand(UUID.randomUUID(), "app", "proof.pdf", "text/plain", checksum, content),
                new DocumentUploadCommand(UUID.randomUUID(), "app", "proof.pdf", "application/pdf", null, content),
                new DocumentUploadCommand(UUID.randomUUID(), "app", "proof.pdf", "application/pdf", "bad", content));
        for (DocumentUploadCommand command : invalid) {
            assertEquals(DocumentException.Code.INVALID_REQUEST,
                    assertThrows(DocumentException.class, () -> DocumentValidator.validate("document-key-12", command)).code());
        }
        assertEquals(DocumentException.Code.INVALID_REQUEST,
                assertThrows(DocumentException.class, () -> DocumentValidator.validate("short", invalid.get(0))).code());
        assertEquals(DocumentException.Code.INVALID_REQUEST,
                assertThrows(DocumentException.class, () -> DocumentValidator.validate("document-key-12", null)).code());
    }
}
