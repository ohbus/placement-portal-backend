package com.subhrodip.placementportal.academics
import io.micronaut.core.annotation.Introspected
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID
@Serdeable @Introspected data class MarkCommand(val institutionId: UUID?, val sessionId: UUID?, val studentId: UUID?, val status: String?) { fun institutionId()=institutionId; fun sessionId()=sessionId; fun studentId()=studentId; fun status()=status }
