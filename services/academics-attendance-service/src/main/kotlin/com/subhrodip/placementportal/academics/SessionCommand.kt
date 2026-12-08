package com.subhrodip.placementportal.academics
import io.micronaut.core.annotation.Introspected
import io.micronaut.serde.annotation.Serdeable
import java.time.LocalDate
import java.util.UUID
@Serdeable @Introspected data class SessionCommand(val institutionId: UUID?, val offeringId: UUID?, val sessionDate: LocalDate?) { fun institutionId()=institutionId; fun offeringId()=offeringId; fun sessionDate()=sessionDate }
