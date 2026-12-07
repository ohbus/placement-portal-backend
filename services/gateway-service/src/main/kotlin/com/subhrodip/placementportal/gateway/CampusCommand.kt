package com.subhrodip.placementportal.gateway

import java.util.UUID
import kotlin.jvm.JvmRecord

@JvmRecord
data class CampusCommand(val institutionId: UUID, val name: String, val active: Boolean, val reason: String?, val mfaAssurance: String?)
