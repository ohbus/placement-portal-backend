package com.subhrodip.placementportal.academics

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import io.micronaut.core.annotation.Introspected
import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

@Serdeable
@Introspected
data class AcademicResult @JsonCreator constructor(
    @param:JsonProperty("id") val id: UUID,
    @param:JsonProperty("institutionId") val institutionId: UUID,
    @param:JsonProperty("state") val state: String,
    @param:JsonProperty("createdAt") val createdAt: Instant,
) { fun id()=id; fun institutionId()=institutionId; fun state()=state; fun createdAt()=createdAt }
