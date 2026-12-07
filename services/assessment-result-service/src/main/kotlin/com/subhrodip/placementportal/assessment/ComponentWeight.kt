package com.subhrodip.placementportal.assessment

import io.micronaut.serde.annotation.Serdeable
import java.math.BigDecimal

@Serdeable
data class ComponentWeight(val name: String?, val weight: BigDecimal?)
