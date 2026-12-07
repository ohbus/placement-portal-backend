package com.subhrodip.placementportal.assessment

import io.micronaut.serde.annotation.Serdeable
import java.math.BigDecimal
import java.util.UUID

@Serdeable
data class MarkCommand @JvmOverloads constructor(
    val institutionId: UUID?,
    val examinationId: UUID?,
    val studentId: UUID?,
    val mark: BigDecimal?,
    val reason: String?,
    val componentMarks: Map<String, BigDecimal>? = emptyMap()
)
