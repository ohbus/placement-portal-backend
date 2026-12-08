package com.subhrodip.placementportal.access

import io.micronaut.serde.annotation.Serdeable
import java.util.UUID
import kotlin.jvm.JvmRecord

@Serdeable
@JvmRecord
data class DepartmentCommand(
    val institutionId: UUID?,
    val campusId: UUID?,
    val name: String?,
    val active: Boolean,
    val reason: String?,
    val mfaAssurance: String?
)
