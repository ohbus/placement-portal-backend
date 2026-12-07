package com.subhrodip.placementportal.runtime

import java.util.UUID

data class CorrelationContext(val correlationId: UUID, val traceparent: String, val institutionId: UUID?, val actorId: String?) {
    init { require(traceparent.isNotBlank()) { "correlation context is incomplete" } }
    fun correlationId() = correlationId; fun traceparent() = traceparent; fun institutionId() = institutionId; fun actorId() = actorId
}
