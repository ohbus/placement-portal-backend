package com.subhrodip.placementportal.admissions;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.configuration.kafka.annotation.KafkaListener;
import io.micronaut.configuration.kafka.annotation.OffsetReset;
import io.micronaut.configuration.kafka.annotation.Topic;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

/** Projects privacy-safe document scan events into the admissions-owned reference table. */
@Singleton
@KafkaListener(groupId = "admissions-document-references", offsetReset = OffsetReset.EARLIEST)
final class DocumentReferenceProjection {
    private static final String TOPIC = "documents.events.v1";
    private final DataSource dataSource;
    private final ObjectMapper objectMapper;

    DocumentReferenceProjection(DataSource dataSource, ObjectMapper objectMapper) {
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;
    }

    @Topic(TOPIC)
    void consume(String payload) {
        try {
            JsonNode event = objectMapper.readTree(payload);
            if (!"1.0".equals(required(event, "specversion"))
                    || !"v1".equals(required(event, "schemaVersion"))
                    || !"document.scan.completed".equals(required(event, "type"))) {
                throw new IllegalArgumentException("unsupported document event");
            }
            JsonNode data = event.path("data");
            UUID eventId = UUID.fromString(required(event, "id"));
            UUID documentId = UUID.fromString(required(data, "documentId"));
            UUID institutionId = UUID.fromString(required(data, "institutionId"));
            String scanStatus = switch (required(data, "scanStatus")) {
                case "AVAILABLE" -> "CLEAN";
                case "QUARANTINED" -> "QUARANTINED";
                default -> throw new IllegalArgumentException("unsupported scan status");
            };
            String ownerHash = required(data, "ownerHash");
            if (!ownerHash.matches("[a-f0-9]{64}")) {
                throw new IllegalArgumentException("invalid owner reference hash");
            }
            Instant expiresAt = Instant.parse(required(data, "expiresAt"));
            if (!expiresAt.isAfter(Instant.now())) {
                throw new IllegalArgumentException("document reference is expired");
            }
            Connection connection = dataSource.getConnection();
            try {
                connection.setAutoCommit(false);
                PreparedStatement receipt = connection.prepareStatement(
                        "insert into document_reference_events(event_id, document_id, institution_id, received_at) "
                                + "values (?, ?, ?, now()) on conflict (event_id) do nothing");
                receipt.setObject(1, eventId);
                receipt.setObject(2, documentId);
                receipt.setObject(3, institutionId);
                if (receipt.executeUpdate() == 0) {
                    connection.rollback();
                    return;
                }
                PreparedStatement statement = connection.prepareStatement(
                        "insert into document_references(document_id, institution_id, applicant_reference, "
                                + "applicant_reference_hash, scan_status, expires_at) values (?, ?, 'event-projection', ?, ?, ?) "
                                + "on conflict (document_id) do update set institution_id=excluded.institution_id, "
                                + "applicant_reference_hash=excluded.applicant_reference_hash, scan_status=excluded.scan_status, "
                                + "expires_at=excluded.expires_at");
                statement.setObject(1, documentId);
                statement.setObject(2, institutionId);
                statement.setString(3, ownerHash);
                statement.setString(4, scanStatus);
                statement.setTimestamp(5, Timestamp.from(expiresAt));
                statement.executeUpdate();
                connection.commit();
            } finally {
                connection.close();
            }
        } catch (Exception failure) {
            throw new IllegalArgumentException("document event projection failed", failure);
        }
    }

    private static String required(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException("document event field is required: " + field);
        }
        return value.textValue();
    }
}
