package com.subhrodip.placementportal.access

import java.util.UUID
import kotlin.jvm.JvmRecord

@JvmRecord
data class RelationshipCommand(
    val institutionId: UUID?,
    val relatedInstitutionId: UUID?,
    val relationshipType: String?,
    val active: Boolean,
    val reason: String?,
    val mfaAssurance: String?
)
