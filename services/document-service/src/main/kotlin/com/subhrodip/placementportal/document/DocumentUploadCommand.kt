package com.subhrodip.placementportal.document

import io.micronaut.serde.annotation.Serdeable
import java.util.UUID

@Serdeable
data class DocumentUploadCommand(
    val institutionId: UUID?,
    val ownerReference: String?,
    val filename: String?,
    val contentType: String?,
    val checksumSha256: String?,
    val content: ByteArray?
)
