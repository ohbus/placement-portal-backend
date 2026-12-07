package com.subhrodip.placementportal.runtime

import java.time.Instant
import java.util.UUID

data class DlqMetadata(val eventId: UUID, val originalTopic: String, val partition: Int, val offset: Long, val attempts: Int, val failedAt: Instant, val errorCode: String, val correlation: CorrelationContext) {
    init { require(originalTopic.isNotBlank() && partition >= 0 && offset >= 0 && attempts >= 1 && errorCode.isNotBlank()) { "DLQ metadata is invalid" } }
    fun eventId() = eventId; fun originalTopic() = originalTopic; fun partition() = partition; fun offset() = offset; fun attempts() = attempts; fun failedAt() = failedAt; fun errorCode() = errorCode; fun correlation() = correlation
}
