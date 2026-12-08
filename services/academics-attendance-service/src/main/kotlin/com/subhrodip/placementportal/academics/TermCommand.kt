package com.subhrodip.placementportal.academics
import io.micronaut.core.annotation.Introspected
import io.micronaut.serde.annotation.Serdeable
import java.time.LocalDate
import java.util.UUID
@Serdeable @Introspected data class TermCommand(val institutionId: UUID?, val yearId: UUID?, val name: String?, val startsOn: LocalDate?, val endsOn: LocalDate?) { fun institutionId()=institutionId; fun yearId()=yearId; fun name()=name; fun startsOn()=startsOn; fun endsOn()=endsOn }
