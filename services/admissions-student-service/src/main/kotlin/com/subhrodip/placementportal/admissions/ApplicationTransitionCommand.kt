package com.subhrodip.placementportal.admissions

import java.util.UUID

data class ApplicationTransitionCommand(val institutionId: UUID?, val action: String?, val requestedItems: List<String>?, val reason: String?)
