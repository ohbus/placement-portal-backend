package com.subhrodip.placementportal.runtime

import java.time.Instant
import java.util.UUID

data class InboxMetadata(val eventId: UUID, val consumer: String, val processedAt: Instant) {
    init { require(consumer.isNotBlank()) { "inbox metadata is invalid" } }
    fun eventId() = eventId; fun consumer() = consumer; fun processedAt() = processedAt
}
