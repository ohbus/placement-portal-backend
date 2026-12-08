package com.subhrodip.placementportal.access

import io.micronaut.serde.annotation.Serdeable
import java.util.UUID
import kotlin.jvm.JvmRecord

@Serdeable
@JvmRecord
data class InstitutionCommand(
    val name: String?,
    val type: String?,
    val awardingInstitutionId: UUID?,
    val reason: String?,
    val mfaAssurance: String?
)
