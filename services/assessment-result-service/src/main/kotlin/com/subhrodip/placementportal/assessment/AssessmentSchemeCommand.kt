package com.subhrodip.placementportal.assessment

import io.micronaut.serde.annotation.Serdeable
import java.math.BigDecimal
import java.util.UUID

@Serdeable
data class AssessmentSchemeCommand @JvmOverloads constructor(
    val institutionId: UUID?,
    val name: String?,
    val passMark: BigDecimal?,
    val maxMark: BigDecimal?,
    val reason: String?,
    val components: List<ComponentWeight?>? = emptyList()
)
