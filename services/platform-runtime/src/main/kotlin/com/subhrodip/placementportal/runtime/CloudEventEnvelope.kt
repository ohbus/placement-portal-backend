package com.subhrodip.placementportal.runtime

import java.time.Instant
import java.util.UUID

data class CloudEventEnvelope(
    val id: UUID, val type: String, val source: String, val time: Instant, val subject: String, val schemaVersion: String,
    val aggregateId: UUID, val institutionId: UUID, val actorId: String, val correlationId: UUID, val causationId: UUID,
    val data: Map<String, Any>,
) {
    init { require(type.isNotBlank() && source.isNotBlank() && subject.isNotBlank() && schemaVersion.matches(SCHEMA_VERSION) && actorId.isNotBlank()) { "event envelope is incomplete" } }
    fun id() = id; fun type() = type; fun source() = source; fun time() = time; fun subject() = subject; fun schemaVersion() = schemaVersion; fun aggregateId() = aggregateId; fun institutionId() = institutionId; fun actorId() = actorId; fun correlationId() = correlationId; fun causationId() = causationId; fun data() = data

    companion object {
        private val SCHEMA_VERSION = Regex("v[0-9]+")
    }
}
