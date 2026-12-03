package com.subhrodip.placementportal.admin;

import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

@Singleton
final class ReplayIdempotencyStore {
    private final DataSource dataSource;

    ReplayIdempotencyStore(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    ReplayResult claim(String issuer, String subject, String scope, UUID institutionId, String idempotencyKey,
                       UUID dlqRecordId, UUID correlationId, String reason, String traceparent) throws SQLException {
        UUID commandId = UUID.randomUUID();
        try (Connection connection = dataSource.getConnection()) {
            int inserted;
            try (PreparedStatement insert = connection.prepareStatement("""
                     insert into replay_commands(scope, idempotency_key, institution_id, actor_issuer,
                         actor_subject, dlq_record_id, command_id, correlation_id, reason, traceparent)
                     values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                     on conflict on constraint replay_command_namespace do nothing
                    """)) {
                insert.setQueryTimeout(5);
                insert.setString(1, scope);
                insert.setString(2, idempotencyKey);
                insert.setObject(3, institutionId);
                insert.setString(4, issuer);
                insert.setString(5, subject);
                insert.setObject(6, dlqRecordId);
                insert.setObject(7, commandId);
                insert.setObject(8, correlationId);
                insert.setString(9, reason);
                insert.setString(10, traceparent);
                inserted = insert.executeUpdate();
            }
            // A new statement sees the winning row even when this insert waited for another transaction.
            return inserted == 1 ? new ReplayResult("ACCEPTED", commandId, correlationId)
                    : existing(connection, issuer, subject, scope, institutionId, idempotencyKey, dlqRecordId);
        }
    }

    private ReplayResult existing(Connection connection, String issuer, String subject, String scope,
                                  UUID institutionId, String idempotencyKey, UUID dlqRecordId) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement("""
                select command_id, correlation_id,
                       actor_issuer = ? and actor_subject = ? and dlq_record_id = ? as equivalent
                from replay_commands
                where scope = ? and idempotency_key = ? and institution_id is not distinct from ?
                """)) {
            select.setQueryTimeout(5);
            select.setString(1, issuer);
            select.setString(2, subject);
            select.setObject(3, dlqRecordId);
            select.setString(4, scope);
            select.setString(5, idempotencyKey);
            select.setObject(6, institutionId);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    throw new SQLException("Replay command acknowledgement unavailable");
                }
                return rows.getBoolean("equivalent")
                        ? new ReplayResult("DUPLICATE", rows.getObject("command_id", UUID.class),
                                rows.getObject("correlation_id", UUID.class))
                        : new ReplayResult("CONFLICT", null, null);
            }
        }
    }

    record ReplayResult(String status, UUID commandId, UUID correlationId) { }
}
