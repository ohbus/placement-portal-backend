package com.subhrodip.placementportal.access;

import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;

@Singleton
public final class OutboxPublisher {
    private final DataSource dataSource;
    private final PlatformEventProducer producer;

    public OutboxPublisher(DataSource dataSource, PlatformEventProducer producer) {
        this.dataSource = dataSource;
        this.producer = producer;
    }

    @Scheduled(fixedDelay = "${placementportal.outbox.poll-interval:1s}")
    void publishAvailable() {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(
                    "select event_id, topic, event_key, payload::text from outbox_events where published_at is null and available_at <= now() order by available_at limit 20 for update skip locked")) {
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        UUID eventId = resultSet.getObject("event_id", UUID.class);
                        String topic = resultSet.getString("topic");
                        String key = resultSet.getString("event_key");
                        String payload = resultSet.getString("payload");
                        try {
                            publish(topic, key, payload);
                            markPublished(connection, eventId);
                        } catch (RuntimeException e) {
                            markFailed(connection, eventId, e.getMessage());
                        }
                    }
                }
            }
            connection.commit();
        } catch (SQLException e) {
            // The next scheduled poll retries after a dependency or connection failure.
        }
    }

    private void publish(String topic, String key, String payload) {
        switch (topic) {
            case "topology.institution.v1" -> producer.institutionCreated(key, payload);
            case "identity.membership.v1" -> producer.membershipChanged(key, payload);
            case "identity.role.v1" -> producer.roleChanged(key, payload);
            case "identity.permission.v1" -> producer.permissionChanged(key, payload);
            default -> throw new IllegalArgumentException("unsupported outbox topic: " + topic);
        }
    }

    private static void markPublished(Connection connection, UUID eventId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "update outbox_events set published_at = now() where event_id = ?")) {
            statement.setObject(1, eventId);
            statement.executeUpdate();
        }
    }

    private static void markFailed(Connection connection, UUID eventId, String error) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "update outbox_events set attempts = attempts + 1, available_at = now() + (? * interval '1 second'), last_error = ? where event_id = ?")) {
            statement.setLong(1, Math.min(60, 1L << Math.min(6, 1)));
            statement.setString(2, error == null ? "publish failed" : error.substring(0, Math.min(500, error.length())));
            statement.setObject(3, eventId);
            statement.executeUpdate();
        }
    }
}
