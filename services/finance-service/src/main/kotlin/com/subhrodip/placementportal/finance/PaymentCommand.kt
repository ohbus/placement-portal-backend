package com.subhrodip.placementportal.finance

import io.micronaut.serde.annotation.Serdeable
import java.math.BigDecimal
import java.util.UUID

@Serdeable
data class PaymentCommand(val institutionId: UUID?, val demandId: UUID?, val amount: BigDecimal?,
                          val outcome: String?, val providerReference: String?, val reason: String?)
