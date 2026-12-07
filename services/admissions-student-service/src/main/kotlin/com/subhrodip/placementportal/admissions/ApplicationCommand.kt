package com.subhrodip.placementportal.admissions

import java.util.UUID

data class ApplicationCommand(val institutionId: UUID?, val cycleId: UUID?, val programmeId: UUID?, val applicantReference: String?, val documentIds: List<UUID?>?)
