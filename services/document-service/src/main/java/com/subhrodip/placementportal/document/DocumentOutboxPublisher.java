package com.subhrodip.placementportal.document;

import io.micrometer.core.instrument.Metrics;
import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;
import org.apache.kafka.clients.producer.RecordMetadata;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

/** Publishes document scan events only after their database transaction commits. */
@Singleton
final class DocumentOutboxPublisher {
    private final DataSource dataSource;
    private final DocumentEventProducer producer;

    DocumentOutboxPublisher(DataSource dataSource, DocumentEventProducer producer) {
        this.dataSource = dataSource;
        this.producer = producer;
    }

    @Scheduled(fixedDelay = "${placementportal.outbox.poll-interval:1s}")
    void publishAvailable() {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement query = connection.prepareStatement(
                    "select event_id, document_id, payload::text from document_outbox "
                            + "where published_at is null order by created_at limit 20 for update skip locked")) {
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        UUID eventId = rows.getObject("event_id", UUID.class);
                        UUID documentId = rows.getObject("document_id", UUID.class);
                        String payload = rows.getString("payload");
                        try {
                            RecordMetadata acknowledgement = producer.publish(documentId.toString(), payload);
                            if (acknowledgement == null) {
                                throw new IllegalStateException("broker acknowledgement missing");
                            }
                            markPublished(connection, eventId);
                            Metrics.counter("placementportal_document_outbox_total", "outcome", "published").increment();
                        } catch (RuntimeException failure) {
                            Metrics.counter("placementportal_document_outbox_total", "outcome", "retry").increment();
                        }
                    }
                }
            }
            connection.commit();
        } catch (SQLException failure) {
            Metrics.counter("placementportal_document_outbox_total", "outcome", "storage_failure").increment();
        }
    }

    private static void markPublished(Connection connection, UUID eventId) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                "update document_outbox set published_at=now() where event_id=?")) {
            update.setObject(1, eventId);
            update.executeUpdate();
        }
    }
}
