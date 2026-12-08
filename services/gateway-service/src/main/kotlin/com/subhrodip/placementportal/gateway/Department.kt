package com.subhrodip.placementportal.gateway

import io.micronaut.serde.annotation.Serdeable
import java.util.UUID
import kotlin.jvm.JvmRecord

@Serdeable
@JvmRecord
data class Department(val departmentId: UUID, val institutionId: UUID, val campusId: UUID, val name: String, val active: Boolean)
