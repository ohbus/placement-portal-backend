package com.subhrodip.placementportal.document

import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

@Serdeable
data class DocumentView(
    val documentId: UUID,
    val institutionId: UUID,
    val ownerReference: String,
    val filename: String,
    val contentType: String,
    val checksumSha256: String,
    val state: DocumentState,
    val expiresAt: Instant?
) {
    fun documentId() = documentId
    fun state() = state
}
