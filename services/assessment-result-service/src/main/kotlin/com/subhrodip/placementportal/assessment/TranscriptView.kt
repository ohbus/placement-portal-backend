package com.subhrodip.placementportal.assessment

import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

@Serdeable
data class TranscriptView(
    val transcriptId: UUID,
    val institutionId: UUID,
    val studentId: UUID,
    val resultVersionId: UUID,
    val documentReference: String,
    val expiresAt: Instant
)
