package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.ErrorDefinition;
import com.subhrodip.placementportal.errors.GovernedException;
import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;
import jakarta.transaction.Transactional;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@Singleton
public class OutboxPublisher {
    private static final Logger LOG = LoggerFactory.getLogger(OutboxPublisher.class);
    private final DataSource dataSource;
    private final PlatformEventProducer producer;

    public OutboxPublisher(DataSource dataSource, PlatformEventProducer producer) {
        this.dataSource = dataSource;
        this.producer = producer;
    }

    @Scheduled(fixedDelay = "${placementportal.outbox.poll-interval:1s}")
    @Transactional
    void publishAvailable() {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(
                    "select event_id, topic, event_key, payload::text, attempts, max_attempts, correlation_id, traceparent "
                            + "from outbox_events "
                            + "where published_at is null and retryable and retry_status in ('PENDING', 'RETRY_PENDING') "
                            + "and available_at <= now() "
                            + "order by available_at limit 20 for update skip locked")) {
                try (ResultSet resultSet = statement.executeQuery()) {
                    while (resultSet.next()) {
                        UUID eventId = resultSet.getObject("event_id", UUID.class);
                        String topic = resultSet.getString("topic");
                        String key = resultSet.getString("event_key");
                        String payload = resultSet.getString("payload");
                        int attempts = resultSet.getInt("attempts");
                        int maxAttempts = resultSet.getInt("max_attempts");
                        UUID correlationId = resultSet.getObject("correlation_id", UUID.class);
                        String traceparent = resultSet.getString("traceparent");
                        try {
                            publish(topic, key, payload);
                            markPublished(connection, eventId);
                        } catch (GovernedException e) {
                            LOG.warn("outbox publish parked errorName={} eventId={}", e.definition().errorName(), eventId);
                            if (markFailed(connection, eventId, attempts, maxAttempts, e.definition(), "MALFORMED")) {
                                persistDeadLetter(connection, eventId, topic, key, payload, attempts + 1,
                                        maxAttempts, e.definition(), correlationId, traceparent);
                            }
                        } catch (RuntimeException e) {
                            LOG.warn("outbox publish failed errorName={} eventId={}",
                                    ErrorCatalog.OUTBOX_PUBLISH_FAILED.errorName(), eventId);
                            if (markFailed(connection, eventId, attempts, maxAttempts,
                                    ErrorCatalog.OUTBOX_PUBLISH_FAILED, "RETRYABLE")) {
                                persistDeadLetter(connection, eventId, topic, key, payload, attempts + 1,
                                        maxAttempts, ErrorCatalog.RETRY_EXHAUSTED, correlationId, traceparent);
                            }
                        }
                    }
                }
            }
            publishPendingDeadLetters(connection);
            connection.commit();
        } catch (SQLException e) {
            LOG.error("outbox poll failed errorName={} code={}",
                    ErrorCatalog.DATABASE_UNAVAILABLE.errorName(), ErrorCatalog.DATABASE_UNAVAILABLE.code());
        }
    }

    private RecordMetadata publish(String topic, String key, String payload) {
        RecordMetadata acknowledgement = switch (topic) {
            case "topology.institution.v1" -> producer.institutionCreated(key, payload);
            case "identity.membership.v1" -> producer.membershipChanged(key, payload);
            case "identity.role.v1" -> producer.roleChanged(key, payload);
            case "identity.permission.v1" -> producer.permissionChanged(key, payload);
            case "topology.campus.v1" -> producer.campusCreated(key, payload);
            case "topology.department.v1" -> producer.departmentCreated(key, payload);
            case "topology.relationship.v1" -> producer.relationshipCreated(key, payload);
            default -> throw new GovernedException(ErrorCatalog.EVENT_CORRUPT);
        };
        return requireAcknowledgement(acknowledgement);
    }

    private static RecordMetadata requireAcknowledgement(RecordMetadata acknowledgement) {
        if (acknowledgement == null) {
            throw new IllegalStateException("broker acknowledgement missing");
        }
        return acknowledgement;
    }

    private static void markPublished(Connection connection, UUID eventId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "update outbox_events set published_at = now(), retry_status = 'PUBLISHED', retryable = true "
                        + "where event_id = ?")) {
            statement.setObject(1, eventId);
            statement.executeUpdate();
        }
    }

    private static boolean markFailed(Connection connection, UUID eventId, int attempts, int maxAttempts,
                                      ErrorDefinition failure, String failureClass) throws SQLException {
        int nextAttempt = attempts + 1;
        boolean retryable = "RETRYABLE".equals(failureClass) && nextAttempt < Math.max(1, maxAttempts);
        boolean deadLettered = !retryable;
        ErrorDefinition reported = retryable ? failure :
                ("RETRYABLE".equals(failureClass) ? ErrorCatalog.RETRY_EXHAUSTED : failure);
        String reportedClass = retryable ? failureClass
                : ("RETRYABLE".equals(failureClass) ? "RETRY_EXHAUSTED" : failureClass);
        try (PreparedStatement statement = connection.prepareStatement(
                "update outbox_events set attempts = ?, available_at = now() + (? * interval '1 second'), "
                        + "last_error = ?, error_code = ?, error_name = ?, failure_class = ?, retryable = ?, "
                        + "retry_status = ?, failed_at = now(), "
                        + "dead_lettered_at = case when ? then now() else dead_lettered_at end where event_id = ?")) {
            statement.setInt(1, nextAttempt);
            long backoffSeconds = Math.min(60, 1L << Math.min(6, nextAttempt));
            statement.setLong(2, backoffSeconds + ThreadLocalRandom.current().nextLong(2));
            statement.setString(3, reported.safeDetail());
            statement.setString(4, reported.code());
            statement.setString(5, reported.errorName());
            statement.setString(6, reportedClass);
            statement.setBoolean(7, retryable);
            statement.setString(8, deadLettered ? "DEAD_LETTER" : "RETRY_PENDING");
            statement.setBoolean(9, deadLettered);
            statement.setObject(10, eventId);
            statement.executeUpdate();
        }
        return deadLettered;
    }

    private static void persistDeadLetter(Connection connection, UUID eventId, String topic, String key,
                                           String payload, int attempts, int maxAttempts, ErrorDefinition failure,
                                           UUID correlationId, String traceparent) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into outbox_dead_letters(event_id, original_topic, event_key, payload, partition, offset_value,
                    attempts, max_attempts, failed_at, error_code, correlation_id, traceparent, quarantine_reason)
                values (?, ?, ?, cast(? as jsonb), 0, 0, ?, ?, now(), ?, ?, ?, ?)
                on conflict (event_id) do nothing
                """)) {
            statement.setObject(1, eventId);
            statement.setString(2, topic);
            statement.setString(3, key);
            statement.setString(4, payload);
            statement.setInt(5, attempts);
            statement.setInt(6, maxAttempts);
            statement.setString(7, failure.code());
            statement.setObject(8, correlationId);
            statement.setString(9, traceparent);
            statement.setString(10, correlationId == null ? "MISSING_CORRELATION_ID" : "NONE");
            statement.executeUpdate();
        }
    }

    private void publishPendingDeadLetters(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                select event_id, original_topic, event_key, payload::text, partition, offset_value, attempts,
                    failed_at, error_code, correlation_id, traceparent, quarantine_reason, dlq_attempts
                from outbox_dead_letters
                where dlq_published_at is null and dlq_status = 'PENDING' and dlq_available_at <= now()
                    and dlq_attempts < max_attempts
                order by failed_at
                limit 20
                for update skip locked
                """)) {
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    UUID eventId = resultSet.getObject("event_id", UUID.class);
                    try {
                        requireAcknowledgement(producer.deadLetter(resultSet.getString("event_key"),
                                deadLetterPayload(resultSet)));
                        markDeadLetterPublished(connection, eventId);
                    } catch (RuntimeException e) {
                        markDeadLetterFailed(connection, eventId, resultSet.getInt("dlq_attempts"));
                    }
                }
            }
        }
    }

    private static String deadLetterPayload(ResultSet resultSet) throws SQLException {
        return "{\"eventId\":\"" + resultSet.getObject("event_id", UUID.class)
                + "\",\"originalTopic\":" + jsonString(resultSet.getString("original_topic"))
                + ",\"partition\":" + resultSet.getInt("partition")
                + ",\"offset\":" + resultSet.getLong("offset_value")
                + ",\"attempts\":" + resultSet.getInt("attempts")
                + ",\"failedAt\":" + jsonString(resultSet.getTimestamp("failed_at").toInstant().toString())
                + ",\"errorCode\":" + jsonString(resultSet.getString("error_code"))
                + ",\"correlationId\":" + jsonString(resultSet.getString("correlation_id"))
                + ",\"traceparent\":" + jsonString(resultSet.getString("traceparent"))
                + ",\"quarantineReason\":" + jsonString(resultSet.getString("quarantine_reason"))
                + ",\"payload\":" + resultSet.getString("payload") + "}";
    }

    private static String jsonString(String value) {
        if (value == null) {
            return "null";
        }
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static void markDeadLetterPublished(Connection connection, UUID eventId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "update outbox_dead_letters set dlq_published_at = now(), dlq_status = 'PUBLISHED' where event_id = ?")) {
            statement.setObject(1, eventId);
            statement.executeUpdate();
        }
    }

    private static void markDeadLetterFailed(Connection connection, UUID eventId, int attempts) throws SQLException {
        int nextAttempt = attempts + 1;
        boolean abandoned = nextAttempt >= 5;
        try (PreparedStatement statement = connection.prepareStatement("""
                update outbox_dead_letters
                set dlq_attempts = ?, dlq_available_at = now() + (? * interval '1 second'),
                    dlq_status = ?, dlq_last_error = ?
                where event_id = ?
                """)) {
            statement.setInt(1, nextAttempt);
            statement.setLong(2, Math.min(60, 1L << Math.min(6, nextAttempt)));
            statement.setString(3, abandoned ? "FAILED" : "PENDING");
            statement.setString(4, ErrorCatalog.OUTBOX_PUBLISH_FAILED.errorName());
            statement.setObject(5, eventId);
            statement.executeUpdate();
        }
    }
}
