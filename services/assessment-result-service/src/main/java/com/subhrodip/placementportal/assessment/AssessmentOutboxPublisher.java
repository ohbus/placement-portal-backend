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
                            + "where published=false and retry_status in ('PENDING','RETRY_PENDING') "
                            + "and available_at<=now() order by created_at limit 20 for update skip locked")) {
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        UUID eventId = rows.getObject("event_id", UUID.class);
                        String aggregateId = rows.getString("aggregate_id");
                        String eventType = rows.getString("event_type");
                        String payload = rows.getString("payload");
                        int attempts = nextAttempt(connection, eventId);
                        try {
                            RecordMetadata acknowledgement = publish(eventType, aggregateId, payload);
                            if (acknowledgement == null) throw new IllegalStateException("broker acknowledgement missing");
                            markPublished(connection, eventId);
                            Metrics.counter("placementportal_assessment_outbox_total", "outcome", "published").increment();
                        } catch (RuntimeException failure) {
                            boolean deadLettered = attempts >= maxAttempts(connection, eventId)
                                    && deadLetter(aggregateId, payload);
                            updateFailure(connection, eventId, attempts, failure, deadLettered);
                            Metrics.counter("placementportal_assessment_outbox_total", "outcome",
                                    deadLettered ? "dlq" : "retry").increment();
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
                "update assessment_outbox set published=true,retry_status='PUBLISHED' where event_id=?")) {
            update.setObject(1, eventId);
            update.executeUpdate();
        }
    }

    private static int nextAttempt(Connection connection, UUID eventId) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                "update assessment_outbox set attempts=attempts+1 where event_id=? returning attempts")) {
            update.setObject(1, eventId);
            try (ResultSet result = update.executeQuery()) {
                if (!result.next()) throw new SQLException("assessment outbox event disappeared");
                return result.getInt(1);
            }
        }
    }

    private static int maxAttempts(Connection connection, UUID eventId) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement(
                "select max_attempts from assessment_outbox where event_id=?")) {
            query.setObject(1, eventId);
            try (ResultSet result = query.executeQuery()) {
                if (!result.next()) throw new SQLException("assessment outbox event disappeared");
                return Math.max(1, result.getInt(1));
            }
        }
    }

    private boolean deadLetter(String aggregateId, String payload) {
        try {
            RecordMetadata acknowledgement = producer.deadLetter(aggregateId, payload);
            return acknowledgement != null;
        } catch (RuntimeException failure) {
            return false;
        }
    }

    private static void updateFailure(Connection connection, UUID eventId, int attempts,
                                      RuntimeException failure, boolean deadLettered) throws SQLException {
        String status = deadLettered ? "DLQ" : "RETRY_PENDING";
        long delay = Math.min(60L, 1L << Math.min(6, attempts));
        try (PreparedStatement update = connection.prepareStatement(
                "update assessment_outbox set attempts=?,retry_status=?,available_at=now()+(? * interval '1 second'),last_error=? where event_id=?")) {
            update.setInt(1, attempts);
            update.setString(2, status);
            update.setLong(3, delay);
            update.setString(4, failure.getClass().getSimpleName());
            update.setObject(5, eventId);
            update.executeUpdate();
        }
    }
}
