package com.subhrodip.placementportal.gateway

import java.util.UUID
import kotlin.jvm.JvmRecord

@JvmRecord
data class InstitutionCommand(val name: String, val type: String, val awardingInstitutionId: UUID?, val reason: String?, val mfaAssurance: String?)
