package com.subhrodip.placementportal.audit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.configuration.kafka.annotation.KafkaListener;
import io.micronaut.configuration.kafka.annotation.OffsetReset;
import io.micronaut.configuration.kafka.annotation.Topic;

import java.time.Instant;
import java.util.UUID;

/** Validates versioned audit events before handing them to the durable sink. */
@KafkaListener(groupId = "audit-ingestion", offsetReset = OffsetReset.EARLIEST)
public final class AuditEventConsumer {
    private static final String TOPIC = "audit.events.v1";
    private final ObjectMapper objectMapper;
    private final AuditIngestionService ingestion;
    private final AuditEventDeadLetterProducer deadLetter;

    public AuditEventConsumer(ObjectMapper objectMapper, AuditIngestionService ingestion,
                              AuditEventDeadLetterProducer deadLetter) {
        this.objectMapper = objectMapper;
        this.ingestion = ingestion;
        this.deadLetter = deadLetter;
    }

    @Topic(TOPIC)
    public void consume(String payload) {
        try {
            ingestion.ingest(decode(objectMapper, payload));
        } catch (AuditIngestionService.ConflictException conflict) {
            deadLetter.deadLetter(eventId(objectMapper, payload), payload);
        } catch (IllegalArgumentException malformed) {
            deadLetter.deadLetter(eventId(objectMapper, payload), payload);
        }
    }

    static AuditIngestionService.AuditEvent decode(ObjectMapper mapper, String payload) {
        try {
            JsonNode root = mapper.readTree(payload);
            require(root, "specversion", "1.0");
            require(root, "schemaVersion", "v1");
            UUID eventId = uuid(root, "id");
            UUID institution = uuid(root, "institutionId");
            UUID target = uuid(root, "aggregateId");
            UUID correlation = uuid(root, "correlationId");
            Instant occurredAt = Instant.parse(text(root, "time"));
            JsonNode data = root.path("data");
            if (!data.isObject()) throw new IllegalArgumentException("audit data is required");
            String action = text(data, "action");
            String outcome = text(data, "outcome");
            String retention = text(data, "retentionClass");
            String actor = text(root, "actorId");
            String reason = data.path("reason").isNull() || data.path("reason").isMissingNode()
                    ? null : text(data, "reason");
            return new AuditIngestionService.AuditEvent(eventId, actor, institution, action, target, outcome,
                    occurredAt, correlation, reason, retention);
        } catch (Exception failure) {
            if (failure instanceof IllegalArgumentException invalid) throw invalid;
            throw new IllegalArgumentException("audit event is malformed", failure);
        }
    }

    private static void require(JsonNode root, String field, String expected) {
        if (!expected.equals(text(root, field))) throw new IllegalArgumentException("unsupported audit envelope");
    }

    private static UUID uuid(JsonNode root, String field) {
        try { return UUID.fromString(text(root, field)); }
        catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("invalid audit UUID", invalid); }
    }

    private static String text(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException("audit field is required: " + field);
        }
        return value.textValue();
    }

    private static String eventId(ObjectMapper mapper, String payload) {
        try { return mapper.readTree(payload).path("id").asText("invalid-event"); }
        catch (Exception ignored) { return "invalid-event"; }
    }
}
