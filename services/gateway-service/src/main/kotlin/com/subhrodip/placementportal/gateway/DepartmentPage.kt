package com.subhrodip.placementportal.gateway

import io.micronaut.serde.annotation.Serdeable
import kotlin.jvm.JvmRecord

@Serdeable
@JvmRecord
data class DepartmentPage(val items: List<Department>, val limit: Int, val nextCursor: String?, val hasNext: Boolean)
