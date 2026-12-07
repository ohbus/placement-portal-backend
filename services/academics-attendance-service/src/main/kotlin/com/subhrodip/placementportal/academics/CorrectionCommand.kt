package com.subhrodip.placementportal.academics
import io.micronaut.core.annotation.Introspected
import java.util.UUID
@Introspected data class CorrectionCommand(val institutionId: UUID?, val markId: UUID?, val status: String?, val reason: String?) { fun institutionId()=institutionId; fun markId()=markId; fun status()=status; fun reason()=reason }
