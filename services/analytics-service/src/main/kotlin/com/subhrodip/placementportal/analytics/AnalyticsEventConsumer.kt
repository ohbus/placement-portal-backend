package com.subhrodip.placementportal.analytics

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.micrometer.core.instrument.Metrics
import io.micronaut.configuration.kafka.annotation.KafkaListener
import io.micronaut.configuration.kafka.annotation.OffsetReset
import io.micronaut.configuration.kafka.annotation.Topic
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.UUID

@KafkaListener(groupId = "analytics-projection", offsetReset = OffsetReset.EARLIEST)
class AnalyticsEventConsumer(
    private val objectMapper: ObjectMapper,
    private val projection: AnalyticsProjectionService,
) {
    @Topic("student.application.v1") fun applicationSubmitted(payload: String) = consume(payload)
    @Topic("student.enrolled.v1") fun enrolled(payload: String) = consume(payload)
    @Topic("academics.registration.v1") fun registration(payload: String) = consume(payload)
    @Topic("attendance.marked.v1") fun attendance(payload: String) = consume(payload)
    @Topic("finance.payment.v1") fun payment(payload: String) = consume(payload)
    @Topic("assessment.result.published.v1") fun resultPublished(payload: String) = consume(payload)
    @Topic("communication.notice.delivered.v1") fun noticeDelivered(payload: String) = consume(payload)

    internal fun consume(payload: String) {
        val event = try {
            decode(objectMapper, payload)
        } catch (invalid: IllegalArgumentException) {
            Metrics.counter("analytics.events", "outcome", "INVALID").increment()
            LOG.warn("Ignoring malformed analytics Kafka event: {}", invalid.message)
            return
        }
        try {
            projection.accept(event)
        } catch (rejected: AnalyticsException) {
            LOG.warn("Ignoring invalid analytics Kafka event {}: {}", event.eventId, rejected.message)
        }
    }

    companion object {
        private val LOG = LoggerFactory.getLogger(AnalyticsEventConsumer::class.java)
        @JvmStatic
        fun decode(mapper: ObjectMapper, payload: String): ProjectionEvent {
            try {
                val root = mapper.readTree(payload)
                require(root, "specversion", "1.0")
                require(root, "schemaVersion", "v1")
                val data = root.get("data")
                if (data == null || !data.isObject) throw IllegalArgumentException("analytics event data is required")
                return ProjectionEvent(
                    uuid(root, "id"), text(root, "type"), uuid(root, "institutionId"),
                    Instant.parse(text(root, "time")), uuid(root, "correlationId"),
                    mapper.convertValue(data, object : TypeReference<Map<String, Any?>>() {}),
                )
            } catch (invalid: IllegalArgumentException) {
                throw invalid
            } catch (failure: Exception) {
                throw IllegalArgumentException("analytics event is malformed", failure)
            }
        }

        private fun require(root: JsonNode, field: String, expected: String) {
            if (expected != text(root, field)) throw IllegalArgumentException("unsupported analytics envelope")
        }

        private fun uuid(root: JsonNode, field: String): UUID = try {
            UUID.fromString(text(root, field))
        } catch (invalid: IllegalArgumentException) {
            throw IllegalArgumentException("invalid analytics UUID", invalid)
        }

        private fun text(root: JsonNode?, field: String): String {
            val value = root?.get(field)
            if (value == null || !value.isTextual || value.textValue().isBlank()) {
                throw IllegalArgumentException("analytics field is required: $field")
            }
            return value.textValue()
        }
    }
}
