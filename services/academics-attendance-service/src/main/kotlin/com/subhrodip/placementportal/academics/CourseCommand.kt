package com.subhrodip.placementportal.academics
import io.micronaut.core.annotation.Introspected
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID
@Serdeable @Introspected data class CourseCommand(val institutionId: UUID?, val code: String?, val name: String?, val credits: Double, val prerequisites: List<UUID>?) { fun institutionId()=institutionId; fun code()=code; fun name()=name; fun credits()=credits; fun prerequisites()=prerequisites }
