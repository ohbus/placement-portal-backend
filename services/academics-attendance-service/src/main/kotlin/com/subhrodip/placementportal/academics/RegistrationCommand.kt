package com.subhrodip.placementportal.academics
import io.micronaut.core.annotation.Introspected
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID
@Serdeable @Introspected data class RegistrationCommand(val institutionId: UUID?, val studentId: UUID?, val offeringId: UUID?) { fun institutionId()=institutionId; fun studentId()=studentId; fun offeringId()=offeringId }
