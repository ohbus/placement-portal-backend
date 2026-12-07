package com.subhrodip.placementportal.academics
import io.micronaut.core.annotation.Introspected
import java.util.UUID
@Introspected data class CurriculumCommand(val institutionId: UUID?, val programmeId: UUID?, val version: String?, val active: Boolean) { fun institutionId()=institutionId; fun programmeId()=programmeId; fun version()=version; fun active()=active }
