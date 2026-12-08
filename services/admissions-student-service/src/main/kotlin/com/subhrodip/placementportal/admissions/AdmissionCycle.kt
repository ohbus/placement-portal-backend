package com.subhrodip.placementportal.admissions

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

@Serdeable
data class AdmissionCycle @JsonCreator constructor(
    @param:JsonProperty("cycleId") val cycleId: UUID,
    @param:JsonProperty("institutionId") val institutionId: UUID,
    @param:JsonProperty("name") val name: String,
    @param:JsonProperty("opensAt") val opensAt: Instant,
    @param:JsonProperty("closesAt") val closesAt: Instant,
    @param:JsonProperty("status") val status: String,
)
