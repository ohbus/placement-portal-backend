package com.subhrodip.placementportal.gateway

import io.micronaut.serde.annotation.Serdeable
import java.util.UUID
import kotlin.jvm.JvmRecord

@Serdeable
@JvmRecord
data class RelationshipCommand(val institutionId: UUID, val relatedInstitutionId: UUID, val relationshipType: String, val active: Boolean, val reason: String?, val mfaAssurance: String?)
