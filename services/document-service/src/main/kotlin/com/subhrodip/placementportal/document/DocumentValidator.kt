package com.subhrodip.placementportal.document

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale

object DocumentValidator {
    private const val MAX_BYTES = 10 * 1024 * 1024
    private val allowedTypes = setOf("application/pdf", "image/jpeg", "image/png")

    @JvmStatic fun validate(idempotencyKey: String?, command: DocumentUploadCommand?) {
        if (idempotencyKey == null || idempotencyKey.length !in 8..128 || command == null ||
            command.institutionId == null || command.ownerReference.isNullOrBlank() || command.filename.isNullOrBlank() ||
            command.content == null || command.content.isEmpty() || command.content.size > MAX_BYTES ||
            command.contentType.isNullOrBlank() || command.contentType.lowercase(Locale.ROOT) !in allowedTypes ||
            command.checksumSha256?.matches(Regex("[0-9a-fA-F]{64}")) != true
        ) throw DocumentException(DocumentException.Code.INVALID_REQUEST)
        if (!sha256(command.content).equals(command.checksumSha256, ignoreCase = true)) {
            throw DocumentException(DocumentException.Code.CHECKSUM_MISMATCH)
        }
    }

    @JvmStatic fun sha256(value: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value))

    @JvmStatic fun intentHash(command: DocumentUploadCommand): String = sha256(
        (command.ownerReference + "\n" + command.filename + "\n" + command.contentType!!.lowercase(Locale.ROOT) + "\n" + sha256(command.content!!))
            .toByteArray(StandardCharsets.UTF_8),
    )
}
