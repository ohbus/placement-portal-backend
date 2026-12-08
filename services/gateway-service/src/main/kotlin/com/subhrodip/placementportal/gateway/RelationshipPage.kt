package com.subhrodip.placementportal.gateway

import io.micronaut.serde.annotation.Serdeable
import kotlin.jvm.JvmRecord

@Serdeable
@JvmRecord
data class RelationshipPage(val items: List<Relationship>, val limit: Int, val nextCursor: String?, val hasNext: Boolean)
