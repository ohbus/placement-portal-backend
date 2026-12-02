package com.subhrodip.placementportal.assessment;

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

/** Publishes assessment events only after their transaction commits. */
@Singleton
final class AssessmentOutboxPublisher {
    private final DataSource dataSource;
    private final AssessmentEventProducer producer;

    AssessmentOutboxPublisher(DataSource dataSource, AssessmentEventProducer producer) {
        this.dataSource = dataSource;
        this.producer = producer;
    }

    @Scheduled(fixedDelay = "${placementportal.outbox.poll-interval:1s}")
    void publishAvailable() {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement query = connection.prepareStatement(
                    "select event_id, aggregate_id, event_type, payload::text from assessment_outbox "
                            + "where published=false order by created_at limit 20 for update skip locked")) {
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        UUID eventId = rows.getObject("event_id", UUID.class);
                        String aggregateId = rows.getString("aggregate_id");
                        String eventType = rows.getString("event_type");
                        String payload = rows.getString("payload");
                        try {
                            RecordMetadata acknowledgement = publish(eventType, aggregateId, payload);
                            if (acknowledgement == null) throw new IllegalStateException("broker acknowledgement missing");
                            markPublished(connection, eventId);
                            Metrics.counter("placementportal_assessment_outbox_total", "outcome", "published").increment();
                        } catch (RuntimeException failure) {
                            Metrics.counter("placementportal_assessment_outbox_total", "outcome", "retry").increment();
                        }
                    }
                }
            }
            connection.commit();
        } catch (SQLException failure) {
            Metrics.counter("placementportal_assessment_outbox_total", "outcome", "storage_failure").increment();
        }
    }

    private RecordMetadata publish(String eventType, String aggregateId, String payload) {
        return switch (eventType) {
            case "assessment.result.published" -> producer.resultPublished(aggregateId, payload);
            case "assessment.result.corrected" -> producer.resultCorrected(aggregateId, payload);
            case "assessment.transcript.generated" -> producer.transcriptGenerated(aggregateId, payload);
            default -> throw new IllegalArgumentException("unsupported assessment event: " + eventType);
        };
    }

    private static void markPublished(Connection connection, UUID eventId) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                "update assessment_outbox set published=true where event_id=?")) {
            update.setObject(1, eventId);
            update.executeUpdate();
        }
    }
}
