package com.subhrodip.placementportal.admissions

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

@Serdeable
data class AdmissionApplication @JsonCreator constructor(
    @param:JsonProperty("applicationId") val applicationId: UUID,
    @param:JsonProperty("institutionId") val institutionId: UUID,
    @param:JsonProperty("cycleId") val cycleId: UUID,
    @param:JsonProperty("programmeId") val programmeId: UUID,
    @param:JsonProperty("state") val state: String,
    @param:JsonProperty("requestedItems") val requestedItems: List<String>,
    @param:JsonProperty("createdAt") val createdAt: Instant,
    @param:JsonProperty("updatedAt") val updatedAt: Instant,
)
