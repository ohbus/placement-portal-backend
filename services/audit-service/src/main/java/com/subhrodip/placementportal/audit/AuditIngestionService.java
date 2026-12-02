package com.subhrodip.placementportal.audit;

import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** Durable, append-only audit sink used by event consumers. */
@Singleton
public class AuditIngestionService {
    private static final String EMPTY_HASH = "";
    private final DataSource dataSource;

    public AuditIngestionService(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public IngestResult ingest(AuditEvent event) {
        validate(event);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                UUID existing = existingEvent(connection, event.eventId());
                if (existing != null) {
                    String stored = storedPayloadHash(connection, existing);
                    if (!stored.equals(payloadHash(event))) {
                        throw new ConflictException("audit event identity conflicts with existing payload");
                    }
                    connection.rollback();
                    return new IngestResult(IngestStatus.DUPLICATE, existing);
                }
                String previous = lockHead(connection, event.institutionId());
                String payloadHash = payloadHash(event);
                String integrityHash = digest(previous + "|" + payloadHash + "|" + event.occurredAt());
                try (PreparedStatement statement = connection.prepareStatement("""
                        insert into audit_events(event_id, actor_id_hash, institution_id, action, target_id,
                          outcome, occurred_at, correlation_id, reason_hash, retention_class, payload_hash,
                          previous_integrity_hash, integrity_hash, created_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """)) {
                    statement.setObject(1, event.eventId());
                    statement.setString(2, digest(event.actorId()));
                    statement.setObject(3, event.institutionId());
                    statement.setString(4, event.action());
                    statement.setObject(5, event.targetId());
                    statement.setString(6, event.outcome());
                    statement.setTimestamp(7, Timestamp.from(event.occurredAt()));
                    statement.setObject(8, event.correlationId());
                    statement.setString(9, event.reason() == null ? null : digest(event.reason()));
                    statement.setString(10, event.retentionClass());
                    statement.setString(11, payloadHash);
                    statement.setString(12, previous);
                    statement.setString(13, integrityHash);
                    statement.setTimestamp(14, Timestamp.from(Instant.now()));
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "update audit_integrity_heads set last_integrity_hash = ?, updated_at = now() where institution_id = ?")) {
                    statement.setString(1, integrityHash);
                    statement.setObject(2, event.institutionId());
                    statement.executeUpdate();
                }
                connection.commit();
                return new IngestResult(IngestStatus.ACCEPTED, event.eventId());
            } catch (RuntimeException | SQLException failure) {
                connection.rollback();
                if (failure instanceof AuditIngestionException exception) throw exception;
                throw new AuditIngestionException("audit storage is unavailable", failure);
            }
        } catch (SQLException failure) {
            throw new AuditIngestionException("audit storage is unavailable", failure);
        }
    }

    public List<AuditEvent> search(UUID institutionId, String action, int limit) {
        if (institutionId == null || limit < 1 || limit > 100) throw new IllegalArgumentException("bounded audit search is required");
        String query = action == null || action.isBlank()
                ? "select event_id, actor_id_hash, institution_id, action, target_id, outcome, occurred_at, correlation_id, reason_hash, retention_class from audit_events where institution_id = ? order by occurred_at desc, event_id desc limit ?"
                : "select event_id, actor_id_hash, institution_id, action, target_id, outcome, occurred_at, correlation_id, reason_hash, retention_class from audit_events where institution_id = ? and action = ? order by occurred_at desc, event_id desc limit ?";
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(query)) {
            statement.setObject(1, institutionId);
            if (action == null || action.isBlank()) statement.setInt(2, limit);
            else { statement.setString(2, action); statement.setInt(3, limit); }
            try (ResultSet results = statement.executeQuery()) {
                var events = new ArrayList<AuditEvent>();
                while (results.next()) events.add(new AuditEvent(results.getObject(1, UUID.class), results.getString(2),
                        results.getObject(3, UUID.class), results.getString(4), results.getObject(5, UUID.class),
                        results.getString(6), results.getTimestamp(7).toInstant(), results.getObject(8, UUID.class),
                        null, results.getString(10)));
                return List.copyOf(events);
            }
        } catch (SQLException failure) {
            throw new AuditIngestionException("audit storage is unavailable", failure);
        }
    }

    /** Verifies the append-only chain and its durable head for one institution. */
    public boolean verifyIntegrity(UUID institutionId) {
        if (institutionId == null) throw new IllegalArgumentException("institution scope is required");
        String expectedPrevious = EMPTY_HASH;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement events = connection.prepareStatement(
                     "select payload_hash, previous_integrity_hash, integrity_hash, occurred_at "
                             + "from audit_events where institution_id = ? order by occurred_at, event_id")) {
            events.setObject(1, institutionId);
            try (ResultSet rows = events.executeQuery()) {
                while (rows.next()) {
                    String previous = rows.getString("previous_integrity_hash");
                    String actual = rows.getString("integrity_hash");
                    String calculated = digest(expectedPrevious + "|" + rows.getString("payload_hash") + "|"
                            + rows.getTimestamp("occurred_at").toInstant());
                    if (!expectedPrevious.equals(previous) || !calculated.equals(actual)) return false;
                    expectedPrevious = actual;
                }
            }
            try (PreparedStatement head = connection.prepareStatement(
                    "select last_integrity_hash from audit_integrity_heads where institution_id = ?")) {
                head.setObject(1, institutionId);
                try (ResultSet result = head.executeQuery()) {
                    return result.next() && expectedPrevious.equals(result.getString(1));
                }
            }
        } catch (SQLException failure) {
            throw new AuditIngestionException("audit storage is unavailable", failure);
        }
    }

    private static UUID existingEvent(Connection connection, UUID eventId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("select event_id from audit_events where event_id = ?")) {
            statement.setObject(1, eventId);
            try (ResultSet result = statement.executeQuery()) { return result.next() ? result.getObject(1, UUID.class) : null; }
        }
    }

    private static String storedPayloadHash(Connection connection, UUID eventId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("select payload_hash from audit_events where event_id = ?")) {
            statement.setObject(1, eventId);
            try (ResultSet result = statement.executeQuery()) { return result.next() ? result.getString(1) : ""; }
        }
    }

    private static String lockHead(Connection connection, UUID institutionId) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement("insert into audit_integrity_heads(institution_id, last_integrity_hash, updated_at) values (?, ?, now()) on conflict (institution_id) do nothing")) {
            insert.setObject(1, institutionId); insert.setString(2, EMPTY_HASH); insert.executeUpdate();
        }
        try (PreparedStatement select = connection.prepareStatement("select last_integrity_hash from audit_integrity_heads where institution_id = ? for update")) {
            select.setObject(1, institutionId);
            try (ResultSet result = select.executeQuery()) { if (!result.next()) throw new AuditIngestionException("audit integrity head is missing"); return result.getString(1); }
        }
    }

    private static String payloadHash(AuditEvent event) {
        return digest(event.eventId() + "|" + event.actorId() + "|" + event.institutionId() + "|"
                + event.action() + "|" + event.targetId() + "|" + event.outcome() + "|" + event.occurredAt()
                + "|" + event.correlationId() + "|" + event.reason() + "|" + event.retentionClass());
    }

    private static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static void validate(AuditEvent event) {
        if (event == null || event.eventId() == null || event.actorId() == null || event.actorId().isBlank()
                || event.actorId().contains("@") || event.institutionId() == null || event.action() == null
                || event.action().isBlank() || event.targetId() == null || event.outcome() == null
                || event.outcome().isBlank() || event.occurredAt() == null || event.correlationId() == null
                || event.retentionClass() == null || event.retentionClass().isBlank()) {
            throw new IllegalArgumentException("audit event is incomplete or contains unsafe identity data");
        }
    }

    public enum IngestStatus { ACCEPTED, DUPLICATE }
    public enum Outcome { SUCCESS, DENIED }
    public record IngestResult(IngestStatus status, UUID eventId) { }
    public record AuditEvent(UUID eventId, String actorId, UUID institutionId, String action, UUID targetId,
                             String outcome, Instant occurredAt, UUID correlationId, String reason,
                             String retentionClass) { }
    public static class AuditIngestionException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public AuditIngestionException(String message) { super(message); }
        public AuditIngestionException(String message, Throwable cause) { super(message, cause); }
    }

    public static final class ConflictException extends AuditIngestionException {
        private static final long serialVersionUID = 1L;

        public ConflictException(String message) { super(message); }
    }
}
