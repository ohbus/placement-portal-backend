package com.subhrodip.placementportal.gateway

import kotlin.jvm.JvmRecord

@JvmRecord
data class DepartmentPage(val items: List<Department>, val limit: Int, val nextCursor: String?, val hasNext: Boolean)
