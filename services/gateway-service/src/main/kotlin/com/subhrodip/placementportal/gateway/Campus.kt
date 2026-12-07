package com.subhrodip.placementportal.gateway

import java.util.UUID
import kotlin.jvm.JvmRecord

@JvmRecord
data class Campus(val campusId: UUID, val institutionId: UUID, val name: String, val active: Boolean)
