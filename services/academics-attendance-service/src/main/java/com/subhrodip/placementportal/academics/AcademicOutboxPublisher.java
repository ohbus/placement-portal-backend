package com.subhrodip.placementportal.academics;

import io.micrometer.core.instrument.Metrics;
import io.micronaut.data.connection.annotation.Connectable;
import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;
import org.apache.kafka.clients.producer.RecordMetadata;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

@Singleton
public class AcademicOutboxPublisher {
    private final DataSource dataSource;
    private final AcademicEventProducer producer;

    public AcademicOutboxPublisher(DataSource dataSource, AcademicEventProducer producer) {
        this.dataSource = dataSource;
        this.producer = producer;
    }

    @Scheduled(fixedDelay = "${placementportal.outbox.poll-interval:1s}")
    @Connectable
    void publishAvailable() {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement query = connection.prepareStatement(
                    "select event_id, aggregate_id, payload::text, attempts, max_attempts "
                            + "from academic_outbox where published_at is null and retry_status in ('PENDING','RETRY_PENDING') "
                            + "and available_at <= now() order by created_at limit 20 for update skip locked")) {
                try (ResultSet rows = query.executeQuery()) {
                    while (rows.next()) {
                        UUID eventId = rows.getObject("event_id", UUID.class);
                        String aggregateId = rows.getObject("aggregate_id", UUID.class).toString();
                        String payload = rows.getString("payload");
                        int attempts = rows.getInt("attempts") + 1;
                        int maxAttempts = Math.max(1, rows.getInt("max_attempts"));
                        try {
                            RecordMetadata acknowledgement = producer.publish(aggregateId, payload);
                            if (acknowledgement == null) throw new IllegalStateException("broker acknowledgement missing");
                            updatePublished(connection, eventId);
                            Metrics.counter("placementportal_academics_outbox_total", "outcome", "published").increment();
                        } catch (RuntimeException failure) {
                            boolean deadLettered = false;
                            if (attempts >= maxAttempts) {
                                try {
                                    RecordMetadata acknowledgement = producer.deadLetter(aggregateId, payload);
                                    deadLettered = acknowledgement != null;
                                } catch (RuntimeException ignored) {
                                    // Keep the row retryable until the DLQ broker acknowledges it.
                                }
                            }
                            updateFailure(connection, eventId, attempts, maxAttempts,
                                    failure.getClass().getSimpleName(), deadLettered);
                            Metrics.counter("placementportal_academics_outbox_total", "outcome",
                                    deadLettered ? "dlq" : "retry").increment();
                        }
                    }
                }
            }
            connection.commit();
        } catch (SQLException failure) {
            Metrics.counter("placementportal_academics_outbox_total", "outcome", "storage_failure").increment();
        }
    }

    private static void updatePublished(Connection connection, UUID eventId) throws SQLException {
        try (PreparedStatement update = connection.prepareStatement(
                "update academic_outbox set published_at=now(), retry_status='PUBLISHED' where event_id=?")) {
            update.setObject(1, eventId);
            update.executeUpdate();
        }
    }

    private static void updateFailure(Connection connection, UUID eventId, int attempts,
                                      int maxAttempts, String error, boolean deadLettered) throws SQLException {
        String status = deadLettered ? "DLQ" : "RETRY_PENDING";
        try (PreparedStatement update = connection.prepareStatement(
                "update academic_outbox set attempts=?, retry_status=?, available_at=now()+(? * interval '1 second'), last_error=? where event_id=?")) {
            update.setInt(1, attempts);
            update.setString(2, status);
            update.setLong(3, Math.min(60, 1L << Math.min(6, attempts)));
            update.setString(4, error.length() > 500 ? error.substring(0, 500) : error);
            update.setObject(5, eventId);
            update.executeUpdate();
        }
    }
}
