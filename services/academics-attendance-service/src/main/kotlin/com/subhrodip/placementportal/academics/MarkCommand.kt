package com.subhrodip.placementportal.academics
import io.micronaut.core.annotation.Introspected
import java.util.UUID
@Introspected data class MarkCommand(val institutionId: UUID?, val sessionId: UUID?, val studentId: UUID?, val status: String?) { fun institutionId()=institutionId; fun sessionId()=sessionId; fun studentId()=studentId; fun status()=status }
