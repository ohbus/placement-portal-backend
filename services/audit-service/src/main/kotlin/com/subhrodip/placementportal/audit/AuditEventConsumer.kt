package com.subhrodip.placementportal.audit

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.configuration.kafka.annotation.KafkaListener
import io.micronaut.configuration.kafka.annotation.OffsetReset
import io.micronaut.configuration.kafka.annotation.Topic
import java.time.Instant
import java.util.UUID

/** Validates versioned audit events before handing them to the durable sink. */
@KafkaListener(groupId = "audit-ingestion", offsetReset = OffsetReset.EARLIEST)
class AuditEventConsumer(
    private val objectMapper: ObjectMapper,
    private val ingestion: AuditIngestionService,
    private val deadLetter: AuditEventDeadLetterProducer,
) {
    @Topic(TOPIC)
    fun consume(payload: String) {
        try {
            ingestion.ingest(decode(objectMapper, payload))
        } catch (_: AuditIngestionService.ConflictException) {
            deadLetter.deadLetter(eventId(objectMapper, payload), payload)
        } catch (_: IllegalArgumentException) {
            deadLetter.deadLetter(eventId(objectMapper, payload), payload)
        }
    }

    companion object {
        private const val TOPIC = "audit.events.v1"

        internal fun decode(mapper: ObjectMapper, payload: String): AuditIngestionService.AuditEvent {
            try {
                val root = mapper.readTree(payload)
                require(root, "specversion", "1.0")
                require(root, "schemaVersion", "v1")
                val eventId = uuid(root, "id")
                val institution = uuid(root, "institutionId")
                val target = uuid(root, "aggregateId")
                val correlation = uuid(root, "correlationId")
                val occurredAt = Instant.parse(text(root, "time"))
                val data = root.path("data")
                if (!data.isObject) throw IllegalArgumentException("audit data is required")
                val action = text(data, "action")
                val outcome = text(data, "outcome")
                val retention = text(data, "retentionClass")
                val actor = text(root, "actorId")
                val reasonNode = data.path("reason")
                val reason = if (reasonNode.isNull || reasonNode.isMissingNode) null else text(data, "reason")
                return AuditIngestionService.AuditEvent(
                    eventId,
                    actor,
                    institution,
                    action,
                    target,
                    outcome,
                    occurredAt,
                    correlation,
                    reason,
                    retention,
                )
            } catch (failure: Exception) {
                if (failure is IllegalArgumentException) throw failure
                throw IllegalArgumentException("audit event is malformed", failure)
            }
        }

        private fun require(root: JsonNode, field: String, expected: String) {
            if (expected != text(root, field)) throw IllegalArgumentException("unsupported audit envelope")
        }

        private fun uuid(root: JsonNode, field: String): UUID =
            try {
                UUID.fromString(text(root, field))
            } catch (invalid: IllegalArgumentException) {
                throw IllegalArgumentException("invalid audit UUID", invalid)
            }

        private fun text(root: JsonNode, field: String): String {
            val value = root.get(field)
            if (value == null || !value.isTextual || value.textValue().isBlank()) {
                throw IllegalArgumentException("audit field is required: $field")
            }
            return value.textValue()
        }

        private fun eventId(mapper: ObjectMapper, payload: String): String =
            try {
                mapper.readTree(payload).path("id").asText("invalid-event")
            } catch (_: Exception) {
                "invalid-event"
            }
    }
}
