package com.subhrodip.placementportal.access

import java.util.UUID
import kotlin.jvm.JvmRecord

@JvmRecord
data class InstitutionCommand(
    val name: String?,
    val type: String?,
    val awardingInstitutionId: UUID?,
    val reason: String?,
    val mfaAssurance: String?
)
