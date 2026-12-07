package com.subhrodip.placementportal.academics
import io.micronaut.core.annotation.Introspected
import java.util.UUID
@Introspected data class ProgrammeCommand(val institutionId: UUID?, val code: String?, val name: String?) { fun institutionId()=institutionId; fun code()=code; fun name()=name }
