package com.subhrodip.placementportal.runtime

import java.time.Instant
import java.util.UUID

data class OutboxMetadata(val eventId: UUID, val topic: String, val attempts: Int, val availableAt: Instant, val correlation: CorrelationContext) {
    init { require(topic.isNotBlank() && attempts >= 0) { "outbox metadata is invalid" } }
    fun eventId() = eventId; fun topic() = topic; fun attempts() = attempts; fun availableAt() = availableAt; fun correlation() = correlation
}
