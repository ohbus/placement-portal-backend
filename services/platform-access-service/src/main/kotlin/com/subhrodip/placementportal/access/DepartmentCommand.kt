package com.subhrodip.placementportal.access

import java.util.UUID
import kotlin.jvm.JvmRecord

@JvmRecord
data class DepartmentCommand(
    val institutionId: UUID?,
    val campusId: UUID?,
    val name: String?,
    val active: Boolean,
    val reason: String?,
    val mfaAssurance: String?
)
