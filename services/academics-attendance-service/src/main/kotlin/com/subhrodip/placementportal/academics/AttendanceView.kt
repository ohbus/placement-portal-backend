package com.subhrodip.placementportal.academics

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
import io.micronaut.core.annotation.Introspected
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID

@Serdeable
@Introspected
data class AttendanceView @JsonCreator constructor(
    @param:JsonProperty("markId") val markId: UUID,
    @param:JsonProperty("institutionId") val institutionId: UUID,
    @param:JsonProperty("sessionId") val sessionId: UUID,
    @param:JsonProperty("studentId") val studentId: UUID,
    @param:JsonProperty("status") val status: String,
    @param:JsonProperty("version") val version: Int,
) { fun markId()=markId; fun institutionId()=institutionId; fun sessionId()=sessionId; fun studentId()=studentId; fun status()=status; fun version()=version }
