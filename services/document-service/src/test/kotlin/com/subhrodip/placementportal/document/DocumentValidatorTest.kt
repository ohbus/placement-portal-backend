package com.subhrodip.placementportal.document

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.util.UUID

internal class DocumentValidatorTest {
    @Test
    fun acceptsMatchingSha256() {
        val content = "synthetic-pdf".toByteArray(StandardCharsets.UTF_8)
        val command = DocumentUploadCommand(
            UUID.randomUUID(), "app-1", "proof.pdf",
            "application/pdf", DocumentValidator.sha256(content), content
        )

        DocumentValidator.validate("document-key-1", command)

        assertEquals(64, DocumentValidator.intentHash(command).length)
        val upperType = DocumentUploadCommand(
            command.institutionId, "app-1", "proof.pdf",
            "Application/PDF", DocumentValidator.sha256(content), content
        )
        assertEquals(DocumentValidator.intentHash(command), DocumentValidator.intentHash(upperType))
    }

    @Test
    fun rejectsChecksumMismatch() {
        val content = "synthetic-pdf".toByteArray(StandardCharsets.UTF_8)
        val command = DocumentUploadCommand(
            UUID.randomUUID(), "app-1", "proof.pdf",
            "application/pdf", "0".repeat(64), content
        )

        assertEquals(
            DocumentException.Code.CHECKSUM_MISMATCH,
            assertThrows(DocumentException::class.java) {
                DocumentValidator.validate("document-key-1", command)
            }.code()
        )
    }

    @Test
    fun rejectsMalformedUploadMetadata() {
        val content = "synthetic-pdf".toByteArray(StandardCharsets.UTF_8)
        val checksum = DocumentValidator.sha256(content)
        val invalid = listOf(
            DocumentUploadCommand(UUID.randomUUID(), "app", "proof.pdf", "application/pdf", checksum, null),
            DocumentUploadCommand(null, "app", "proof.pdf", "application/pdf", checksum, content),
            DocumentUploadCommand(UUID.randomUUID(), "", "proof.pdf", "application/pdf", checksum, content),
            DocumentUploadCommand(UUID.randomUUID(), "app", "", "application/pdf", checksum, content),
            DocumentUploadCommand(UUID.randomUUID(), "app", "proof.pdf", null, checksum, content),
            DocumentUploadCommand(UUID.randomUUID(), "app", "proof.pdf", "application/pdf", checksum, ByteArray(0)),
            DocumentUploadCommand(UUID.randomUUID(), "app", "proof.pdf", "application/pdf", checksum, ByteArray(10 * 1024 * 1024 + 1)),
            DocumentUploadCommand(UUID.randomUUID(), "app", "proof.pdf", "text/plain", checksum, content),
            DocumentUploadCommand(UUID.randomUUID(), "app", "proof.pdf", "application/pdf", null, content),
            DocumentUploadCommand(UUID.randomUUID(), "app", "proof.pdf", "application/pdf", "bad", content)
        )
        for (command in invalid) {
            assertEquals(
                DocumentException.Code.INVALID_REQUEST,
                assertThrows(DocumentException::class.java) {
                    DocumentValidator.validate("document-key-12", command)
                }.code()
            )
        }
        assertEquals(
            DocumentException.Code.INVALID_REQUEST,
            assertThrows(DocumentException::class.java) {
                DocumentValidator.validate("short", invalid[0])
            }.code()
        )
        assertEquals(
            DocumentException.Code.INVALID_REQUEST,
            assertThrows(DocumentException::class.java) {
                DocumentValidator.validate("document-key-12", null)
            }.code()
        )
    }
}
