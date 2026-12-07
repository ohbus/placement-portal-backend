package com.subhrodip.placementportal.assessment

import io.micronaut.serde.annotation.Serdeable
import java.math.BigDecimal

@Serdeable
data class CorrectionCommand(val mark: BigDecimal?)
