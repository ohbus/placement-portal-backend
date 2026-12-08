package com.subhrodip.placementportal.admissions

import io.micronaut.serde.annotation.Serdeable
import java.util.UUID

@Serdeable
data class EnrolmentCommand(val applicationId: UUID?, val institutionId: UUID?, val operatingInstitutionId: UUID?, val awardingInstitutionId: UUID?)
