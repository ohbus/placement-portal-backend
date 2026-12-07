package com.subhrodip.placementportal.finance

import io.micronaut.serde.annotation.Serdeable
import java.math.BigDecimal
import java.util.UUID

@Serdeable
data class DemandCommand(val institutionId: UUID?, val studentId: UUID?, val academicTermId: UUID?,
                         val amount: BigDecimal?, val concession: BigDecimal?, val dueDate: String?,
                         val reason: String?)
