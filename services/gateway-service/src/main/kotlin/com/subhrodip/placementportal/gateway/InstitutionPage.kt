package com.subhrodip.placementportal.gateway

import kotlin.jvm.JvmRecord

@JvmRecord
data class InstitutionPage(val items: List<Institution>, val limit: Int, val nextCursor: String?, val hasNext: Boolean)
