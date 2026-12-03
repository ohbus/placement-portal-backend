package com.subhrodip.placementportal.analytics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import io.micronaut.configuration.kafka.annotation.KafkaListener;
import io.micronaut.configuration.kafka.annotation.OffsetReset;
import io.micronaut.configuration.kafka.annotation.Topic;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Projects privacy-safe domain CloudEvents from Kafka into analytics. */
@KafkaListener(groupId = "analytics-projection", offsetReset = OffsetReset.EARLIEST)
public final class AnalyticsEventConsumer {
    private final ObjectMapper objectMapper;
    private final AnalyticsProjectionService projection;

    public AnalyticsEventConsumer(ObjectMapper objectMapper, AnalyticsProjectionService projection) {
        this.objectMapper = objectMapper;
        this.projection = projection;
    }

    @Topic("student.application.v1")
    public void applicationSubmitted(String payload) {
        consume(payload);
    }

    @Topic("student.enrolled.v1")
    public void enrolled(String payload) {
        consume(payload);
    }

    @Topic("academics.registration.v1")
    public void registration(String payload) {
        consume(payload);
    }

    @Topic("attendance.marked.v1")
    public void attendance(String payload) {
        consume(payload);
    }

    @Topic("finance.payment.v1")
    public void payment(String payload) {
        consume(payload);
    }

    @Topic("assessment.result.published.v1")
    public void resultPublished(String payload) {
        consume(payload);
    }

    @Topic("communication.notice.delivered.v1")
    public void noticeDelivered(String payload) {
        consume(payload);
    }

    void consume(String payload) {
        projection.accept(decode(objectMapper, payload));
    }

    static ProjectionEvent decode(ObjectMapper mapper, String payload) {
        try {
            JsonNode root = mapper.readTree(payload);
            require(root, "specversion", "1.0");
            require(root, "schemaVersion", "v1");
            UUID eventId = uuid(root, "id");
            UUID institutionId = uuid(root, "institutionId");
            UUID correlationId = uuid(root, "correlationId");
            String type = text(root, "type");
            Instant occurredAt = Instant.parse(text(root, "time"));
            JsonNode data = root.get("data");
            if (data == null || !data.isObject()) {
                throw new IllegalArgumentException("analytics event data is required");
            }
            return new ProjectionEvent(eventId, type, institutionId, occurredAt, correlationId,
                    mapper.convertValue(data, new TypeReference<Map<String, Object>>() { }));
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (Exception failure) {
            throw new IllegalArgumentException("analytics event is malformed", failure);
        }
    }

    private static void require(JsonNode root, String field, String expected) {
        if (!expected.equals(text(root, field))) {
            throw new IllegalArgumentException("unsupported analytics envelope");
        }
    }

    private static UUID uuid(JsonNode root, String field) {
        try {
            return UUID.fromString(text(root, field));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("invalid analytics UUID", invalid);
        }
    }

    private static String text(JsonNode root, String field) {
        JsonNode value = root == null ? null : root.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException("analytics field is required: " + field);
        }
        return value.textValue();
    }
}
