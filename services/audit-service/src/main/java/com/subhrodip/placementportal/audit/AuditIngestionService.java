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
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.Base64;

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
                Instant occurredAt = normalizedOccurredAt(event.occurredAt());
                String integrityHash = digest(previous + "|" + payloadHash + "|" + occurredAt);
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
                    statement.setTimestamp(7, Timestamp.from(occurredAt));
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
        return search(institutionId, null, null, action, null, null, null, limit);
    }

    public List<AuditEvent> search(UUID institutionId, String actorHash, UUID targetId, String action,
                                   String outcome, Instant from, Instant to, int limit) {
        return search(institutionId, actorHash, targetId, action, outcome, from, to, null, null, limit);
    }

    public List<AuditEvent> search(UUID institutionId, String actorHash, UUID targetId, String action,
                                   String outcome, Instant from, Instant to, UUID correlationId, String cursor,
                                   int limit) {
        if (institutionId == null || limit < 1 || limit > 100) throw new IllegalArgumentException("bounded audit search is required");
        if (from != null && to != null && from.isAfter(to)) throw new IllegalArgumentException("audit time range is invalid");
        Cursor decoded = decodeCursor(cursor);
        var predicates = new ArrayList<String>();
        var parameters = new ArrayList<Object>();
        predicates.add("institution_id = ?");
        parameters.add(institutionId);
        if (actorHash != null && !actorHash.isBlank()) { predicates.add("actor_id_hash = ?"); parameters.add(actorHash); }
        if (targetId != null) { predicates.add("target_id = ?"); parameters.add(targetId); }
        if (action != null && !action.isBlank()) { predicates.add("action = ?"); parameters.add(action); }
        if (outcome != null && !outcome.isBlank()) { predicates.add("outcome = ?"); parameters.add(outcome); }
        if (from != null) { predicates.add("occurred_at >= ?"); parameters.add(Timestamp.from(from)); }
        if (to != null) { predicates.add("occurred_at <= ?"); parameters.add(Timestamp.from(to)); }
        if (correlationId != null) { predicates.add("correlation_id = ?"); parameters.add(correlationId); }
        if (decoded != null) {
            predicates.add("(occurred_at, event_id) < (?, ?)");
            parameters.add(Timestamp.from(decoded.occurredAt()));
            parameters.add(decoded.eventId());
        }
        String query = "select event_id, actor_id_hash, institution_id, action, target_id, outcome, occurred_at, correlation_id, reason_hash, retention_class from audit_events where "
                + String.join(" and ", predicates) + " order by occurred_at desc, event_id desc limit ?";
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(query)) {
            int parameterIndex = 1;
            for (Object parameter : parameters) statement.setObject(parameterIndex++, parameter);
            statement.setInt(parameterIndex, limit);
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

    public List<AuditEvent> searchGlobal(String actorHash, UUID targetId, String action,
                                         String outcome, Instant from, Instant to, int limit) {
        return searchGlobal(actorHash, targetId, action, outcome, from, to, null, null, limit);
    }

    public List<AuditEvent> searchGlobal(String actorHash, UUID targetId, String action,
                                         String outcome, Instant from, Instant to, UUID correlationId,
                                         String cursor, int limit) {
        if (limit < 1 || limit > 100) throw new IllegalArgumentException("bounded audit search is required");
        if (from != null && to != null && from.isAfter(to)) throw new IllegalArgumentException("audit time range is invalid");
        Cursor decoded = decodeCursor(cursor);
        var predicates = new ArrayList<String>();
        var parameters = new ArrayList<Object>();
        if (actorHash != null && !actorHash.isBlank()) { predicates.add("actor_id_hash = ?"); parameters.add(actorHash); }
        if (targetId != null) { predicates.add("target_id = ?"); parameters.add(targetId); }
        if (action != null && !action.isBlank()) { predicates.add("action = ?"); parameters.add(action); }
        if (outcome != null && !outcome.isBlank()) { predicates.add("outcome = ?"); parameters.add(outcome); }
        if (from != null) { predicates.add("occurred_at >= ?"); parameters.add(Timestamp.from(from)); }
        if (to != null) { predicates.add("occurred_at <= ?"); parameters.add(Timestamp.from(to)); }
        if (correlationId != null) { predicates.add("correlation_id = ?"); parameters.add(correlationId); }
        if (decoded != null) {
            predicates.add("(occurred_at, event_id) < (?, ?)");
            parameters.add(Timestamp.from(decoded.occurredAt()));
            parameters.add(decoded.eventId());
        }
        String query = "select event_id, actor_id_hash, institution_id, action, target_id, outcome, occurred_at, correlation_id, reason_hash, retention_class from audit_events"
                + (predicates.isEmpty() ? "" : " where " + String.join(" and ", predicates))
                + " order by occurred_at desc, event_id desc limit ?";
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(query)) {
            int parameterIndex = 1;
            for (Object parameter : parameters) statement.setObject(parameterIndex++, parameter);
            statement.setInt(parameterIndex, limit);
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

    private static Cursor decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) return null;
        try {
            String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String[] parts = decoded.split("\\|", -1);
            if (parts.length != 2) throw new IllegalArgumentException("invalid audit cursor");
            return new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("invalid audit cursor", invalid);
        }
    }

    public static String cursor(AuditEvent event) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                (event.occurredAt() + "|" + event.eventId()).getBytes(StandardCharsets.UTF_8));
    }

    private record Cursor(Instant occurredAt, UUID eventId) { }

    /** Verifies the append-only chain and its durable head for one institution. */
    public boolean verifyIntegrity(UUID institutionId) {
        if (institutionId == null) throw new IllegalArgumentException("institution scope is required");
        String expectedPrevious = EMPTY_HASH;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement events = connection.prepareStatement(
                     "select payload_hash, previous_integrity_hash, integrity_hash, occurred_at "
                             + "from audit_events where institution_id = ? order by created_at, event_id")) {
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
                + event.action() + "|" + event.targetId() + "|" + event.outcome() + "|"
                + normalizedOccurredAt(event.occurredAt())
                + "|" + event.correlationId() + "|" + event.reason() + "|" + event.retentionClass());
    }

    private static Instant normalizedOccurredAt(Instant occurredAt) {
        return occurredAt.truncatedTo(ChronoUnit.MICROS);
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
