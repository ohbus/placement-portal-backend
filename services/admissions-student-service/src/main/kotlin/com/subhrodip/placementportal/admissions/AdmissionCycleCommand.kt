package com.subhrodip.placementportal.admissions

import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

@Serdeable
data class AdmissionCycleCommand(val institutionId: UUID?, val name: String?, val opensAt: Instant?, val closesAt: Instant?)
