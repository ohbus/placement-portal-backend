package com.subhrodip.placementportal.finance

import io.micronaut.serde.annotation.Serdeable
import java.math.BigDecimal
import java.util.UUID

@Serdeable
data class PaymentView(val paymentId: UUID, val demandId: UUID, val institutionId: UUID,
                       val amount: BigDecimal, val providerReference: String, val status: String,
                       val duplicate: Boolean)
