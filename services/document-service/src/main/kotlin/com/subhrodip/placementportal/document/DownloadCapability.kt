package com.subhrodip.placementportal.document

import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

@Serdeable
data class DownloadCapability(val documentId: UUID, val url: String, val expiresAt: Instant) {
    fun url() = url
    fun expiresAt() = expiresAt
}
