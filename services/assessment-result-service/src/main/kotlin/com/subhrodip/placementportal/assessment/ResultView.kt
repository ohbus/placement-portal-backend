package com.subhrodip.placementportal.assessment

import io.micronaut.serde.annotation.Serdeable
import java.math.BigDecimal
import java.util.UUID

@Serdeable
data class ResultView(
    val resultId: UUID,
    val institutionId: UUID,
    val studentId: UUID,
    val examinationId: UUID,
    val mark: BigDecimal,
    val grade: String,
    val sgpa: BigDecimal,
    val cgpa: BigDecimal,
    val version: Int,
    val state: String
)
