package com.subhrodip.placementportal.gateway

import io.micronaut.serde.annotation.Serdeable
import kotlin.jvm.JvmRecord

@Serdeable
@JvmRecord
data class InstitutionPage(val items: List<Institution>, val limit: Int, val nextCursor: String?, val hasNext: Boolean)
