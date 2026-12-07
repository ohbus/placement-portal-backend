package com.subhrodip.placementportal.gateway

import kotlin.jvm.JvmRecord

@JvmRecord
data class RelationshipPage(val items: List<Relationship>, val limit: Int, val nextCursor: String?, val hasNext: Boolean)
