package com.subhrodip.placementportal.admissions

import java.util.UUID

data class EnrolmentCommand(val applicationId: UUID?, val institutionId: UUID?, val operatingInstitutionId: UUID?, val awardingInstitutionId: UUID?)
