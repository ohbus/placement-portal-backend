package com.subhrodip.placementportal.finance

import io.micronaut.serde.annotation.Serdeable
import java.math.BigDecimal
import java.util.UUID

@Serdeable
data class FeeStructureCommand(val institutionId: UUID?, val academicTermId: UUID?, val name: String?,
                               val amount: BigDecimal?, val reason: String?)
