package com.subhrodip.placementportal.finance

import io.micronaut.serde.annotation.Serdeable
import java.math.BigDecimal
import java.util.UUID

@Serdeable
data class InstalmentCommand(val institutionId: UUID?, val demandId: UUID?, val amount: BigDecimal?,
                             val dueDate: String?, val reason: String?)
