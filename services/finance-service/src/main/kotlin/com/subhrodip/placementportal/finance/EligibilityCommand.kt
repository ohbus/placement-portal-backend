package com.subhrodip.placementportal.finance

import io.micronaut.serde.annotation.Serdeable
import java.util.UUID

@Serdeable
data class EligibilityCommand(val institutionId: UUID?, val academicTermId: UUID?, val studentId: UUID?,
                              val eligible: Boolean, val validUntil: String?, val reason: String?)
