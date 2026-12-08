package com.subhrodip.placementportal.admissions

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

@Serdeable
data class Enrolment @JsonCreator constructor(
    @param:JsonProperty("enrolmentId") val enrolmentId: UUID,
    @param:JsonProperty("applicationId") val applicationId: UUID,
    @param:JsonProperty("studentId") val studentId: UUID,
    @param:JsonProperty("linkageId") val linkageId: UUID,
    @param:JsonProperty("institutionId") val institutionId: UUID,
    @param:JsonProperty("operatingInstitutionId") val operatingInstitutionId: UUID,
    @param:JsonProperty("awardingInstitutionId") val awardingInstitutionId: UUID,
    @param:JsonProperty("status") val status: String,
    @param:JsonProperty("enrolledAt") val enrolledAt: Instant,
)
