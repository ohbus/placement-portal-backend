package com.subhrodip.placementportal.academics
import io.micronaut.core.annotation.Introspected
import java.util.UUID
@Introspected data class RegistrationCommand(val institutionId: UUID?, val studentId: UUID?, val offeringId: UUID?) { fun institutionId()=institutionId; fun studentId()=studentId; fun offeringId()=offeringId }
