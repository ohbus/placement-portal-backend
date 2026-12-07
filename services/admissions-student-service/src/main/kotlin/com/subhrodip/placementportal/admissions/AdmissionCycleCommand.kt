package com.subhrodip.placementportal.admissions

import java.time.Instant
import java.util.UUID

data class AdmissionCycleCommand(val institutionId: UUID?, val name: String?, val opensAt: Instant?, val closesAt: Instant?)
