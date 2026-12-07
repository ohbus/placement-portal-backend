package com.subhrodip.placementportal.communication

import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

@Serdeable
data class NoticeView(
    val noticeId: UUID,
    val institutionId: UUID,
    val templateName: String,
    val templateVersion: Int,
    val state: NoticeState,
    val recipientCount: Int,
    val sentCount: Int,
    val failedCount: Int,
    val dlqCount: Int,
    val correlationId: UUID,
    val createdAt: Instant
) {
    fun noticeId() = noticeId
    fun institutionId() = institutionId
    fun templateName() = templateName
    fun templateVersion() = templateVersion
    fun state() = state
    fun recipientCount() = recipientCount
    fun sentCount() = sentCount
    fun failedCount() = failedCount
    fun dlqCount() = dlqCount
    fun correlationId() = correlationId
    fun createdAt() = createdAt
}
