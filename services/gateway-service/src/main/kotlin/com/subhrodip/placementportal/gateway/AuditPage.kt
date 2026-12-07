package com.subhrodip.placementportal.gateway

import kotlin.jvm.JvmRecord

@JvmRecord
data class AuditPage(val items: List<AuditRecord>, val limit: Int, val nextCursor: String?, val hasNext: Boolean)
