package com.subhrodip.placementportal.communication

import io.micronaut.serde.annotation.Serdeable
import java.util.UUID

@Serdeable
data class NoticeCommand(
    val institutionId: UUID?,
    val templateName: String?,
    val templateVersion: Int,
    val audience: String?,
    val subject: String?,
    val body: String?,
    val recipients: List<RecipientCommand>?
) {
    fun institutionId() = institutionId
    fun templateName() = templateName
    fun templateVersion() = templateVersion
    fun audience() = audience
    fun subject() = subject
    fun body() = body
    fun recipients() = recipients
}

