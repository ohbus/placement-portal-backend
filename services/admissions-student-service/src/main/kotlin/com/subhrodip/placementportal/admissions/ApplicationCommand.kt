package com.subhrodip.placementportal.admissions

import io.micronaut.serde.annotation.Serdeable
import java.util.UUID

@Serdeable
data class ApplicationCommand(val institutionId: UUID?, val cycleId: UUID?, val programmeId: UUID?, val applicantReference: String?, val documentIds: List<UUID?>?)
