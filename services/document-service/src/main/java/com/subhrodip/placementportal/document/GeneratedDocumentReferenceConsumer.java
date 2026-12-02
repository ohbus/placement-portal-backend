package com.subhrodip.placementportal.document;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.configuration.kafka.annotation.KafkaListener;
import io.micronaut.configuration.kafka.annotation.OffsetReset;
import io.micronaut.configuration.kafka.annotation.Topic;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

/** Projects assessment transcript references into the document service without copying document bytes. */
@KafkaListener(groupId = "document-transcript-projection", offsetReset = OffsetReset.EARLIEST)
@Singleton
public final class GeneratedDocumentReferenceConsumer {
    private static final String TOPIC = "assessment.transcript.generated.v1";

    private final DataSource dataSource;
    private final ObjectMapper objectMapper;

    public GeneratedDocumentReferenceConsumer(DataSource dataSource, ObjectMapper objectMapper) {
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;
    }

    @Topic(TOPIC)
    public void consume(String payload) {
        try {
            JsonNode root = objectMapper.readTree(payload);
            require(root, "specversion", "1.0");
            require(root, "schemaVersion", "v1");
            UUID eventId = uuid(root, "id");
            UUID institutionId = uuid(root, "institutionId");
            UUID correlationId = uuid(root, "correlationId");
            JsonNode data = root.path("data");
            UUID studentId = uuid(data, "studentId");
            UUID resultVersionId = uuid(data, "resultVersionId");
            UUID transcriptId = uuid(root, "aggregateId");
            String reference = text(data, "documentReference");
            String traceparent = root.path("traceparent").isTextual() ? root.path("traceparent").textValue() : null;
            if (!reference.startsWith("private://transcripts/")) {
                throw new IllegalArgumentException("transcript reference must remain private");
            }
            project(eventId, institutionId, studentId, resultVersionId, transcriptId, reference, correlationId,
                    traceparent);
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (Exception failure) {
            throw new IllegalArgumentException("transcript event is malformed", failure);
        }
    }

    private void project(UUID eventId, UUID institutionId, UUID studentId, UUID resultVersionId, UUID transcriptId,
                         String reference, UUID correlationId, String traceparent) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(
                    "insert into generated_document_references(event_id,institution_id,transcript_id,student_id,result_version_id,"
                            + "source_reference,correlation_id,traceparent,created_at) values (?,?,?,?,?,?,?, ?,now()) "
                            + "on conflict (event_id) do nothing")) {
                statement.setObject(1, eventId);
                statement.setObject(2, institutionId);
                statement.setObject(3, transcriptId);
                statement.setObject(4, studentId);
                statement.setObject(5, resultVersionId);
                statement.setString(6, reference);
                statement.setObject(7, correlationId);
                statement.setString(8, traceparent);
                statement.executeUpdate();
            }
            connection.commit();
        } catch (SQLException failure) {
            throw new DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE);
        }
    }

    private static void require(JsonNode root, String field, String expected) {
        if (!expected.equals(text(root, field))) throw new IllegalArgumentException("unsupported event envelope");
    }

    private static UUID uuid(JsonNode root, String field) {
        try {
            return UUID.fromString(text(root, field));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("invalid transcript event UUID", invalid);
        }
    }

    private static String text(JsonNode root, String field) {
        JsonNode value = root.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException("transcript event field is required: " + field);
        }
        return value.textValue();
    }
}
