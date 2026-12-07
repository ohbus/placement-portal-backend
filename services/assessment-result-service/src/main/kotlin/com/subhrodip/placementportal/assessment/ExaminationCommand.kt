package com.subhrodip.placementportal.assessment

import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

@Serdeable
data class ExaminationCommand(
    val institutionId: UUID?,
    val schemeId: UUID?,
    val courseId: UUID?,
    val termId: UUID?,
    val startsAt: Instant?,
    val reason: String?
)
