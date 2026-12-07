package com.subhrodip.placementportal.academics
import io.micronaut.core.annotation.Introspected
import java.time.LocalDate
import java.util.UUID
@Introspected data class SessionCommand(val institutionId: UUID?, val offeringId: UUID?, val sessionDate: LocalDate?) { fun institutionId()=institutionId; fun offeringId()=offeringId; fun sessionDate()=sessionDate }
