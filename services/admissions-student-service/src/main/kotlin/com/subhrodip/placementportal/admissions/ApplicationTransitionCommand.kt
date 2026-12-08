package com.subhrodip.placementportal.admissions

import io.micronaut.serde.annotation.Serdeable
import java.util.UUID

@Serdeable
data class ApplicationTransitionCommand(val institutionId: UUID?, val action: String?, val requestedItems: List<String>?, val reason: String?)
