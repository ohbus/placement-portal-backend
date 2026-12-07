package com.subhrodip.placementportal.gateway

import kotlin.jvm.JvmRecord

@JvmRecord
data class CampusPage(val items: List<Campus>, val limit: Int, val nextCursor: String?, val hasNext: Boolean)
