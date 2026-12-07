package com.subhrodip.placementportal.gateway

import java.util.UUID
import kotlin.jvm.JvmRecord

@JvmRecord
data class Department(val departmentId: UUID, val institutionId: UUID, val campusId: UUID, val name: String, val active: Boolean)
