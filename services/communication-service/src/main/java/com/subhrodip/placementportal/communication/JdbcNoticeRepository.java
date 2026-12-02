package com.subhrodip.placementportal.communication;

import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Singleton
public final class JdbcNoticeRepository implements NoticeRepository {
    private final DataSource dataSource;

    public JdbcNoticeRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public Optional<StoredNotice> findByIdempotency(UUID institutionId, String idempotencyKey) {
        return find("select * from notices where institution_id = ? and idempotency_key = ?", institutionId,
                idempotencyKey);
    }

    @Override
    public Optional<StoredNotice> findById(UUID institutionId, UUID noticeId) {
        return find("select * from notices where institution_id = ? and notice_id = ?", institutionId, noticeId);
    }

    @Override
    public boolean replayRecorded(UUID institutionId, UUID noticeId, String idempotencyKey) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "select 1 from notice_replays where institution_id = ? and notice_id = ? and idempotency_key = ?")) {
            statement.setObject(1, institutionId);
            statement.setObject(2, noticeId);
            statement.setString(3, idempotencyKey);
            try (ResultSet results = statement.executeQuery()) {
                return results.next();
            }
        } catch (SQLException exception) {
            throw new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, exception);
        }
    }

    @Override
    public void recordReplay(UUID institutionId, UUID noticeId, String idempotencyKey) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "insert into notice_replays(institution_id, notice_id, idempotency_key) values (?, ?, ?)")) {
            statement.setObject(1, institutionId);
            statement.setObject(2, noticeId);
            statement.setString(3, idempotencyKey);
            statement.executeUpdate();
        } catch (SQLException exception) {
            if ("23505".equals(exception.getSQLState())) {
                throw new NoticeException(NoticeException.Code.IDEMPOTENCY_CONFLICT, exception);
            }
            throw new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, exception);
        }
    }

    private Optional<StoredNotice> find(String sql, UUID institutionId, Object value) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, institutionId);
            statement.setObject(2, value);
            try (ResultSet results = statement.executeQuery()) {
                if (!results.next()) {
                    return Optional.empty();
                }
                return Optional.of(readNotice(connection, results));
            }
        } catch (SQLException exception) {
            throw new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, exception);
        }
    }

    @Override
    public void insert(StoredNotice notice) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement statement = connection.prepareStatement(
                        "insert into notices(notice_id, institution_id, idempotency_key, fingerprint, template_name, "
                                + "template_version, audience, subject, body, state, correlation_id, traceparent, actor_reference, created_at) "
                                + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    statement.setObject(1, notice.noticeId());
                    statement.setObject(2, notice.institutionId());
                    statement.setString(3, notice.idempotencyKey());
                    statement.setString(4, notice.fingerprint());
                    statement.setString(5, notice.templateName());
                    statement.setInt(6, notice.templateVersion());
                    statement.setString(7, notice.audience());
                    statement.setString(8, notice.subject());
                    statement.setString(9, notice.body());
                    statement.setString(10, notice.state().name());
                    statement.setObject(11, notice.correlationId());
                    statement.setString(12, notice.traceparent());
                    statement.setString(13, notice.actorReference());
                    statement.setTimestamp(14, Timestamp.from(notice.createdAt()));
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "insert into notice_recipients(recipient_id, notice_id, institution_id, subject_reference, "
                                + "channel, destination, state, attempts) values (?, ?, ?, ?, ?, ?, ?, ?)")) {
                    for (StoredRecipient recipient : notice.recipients()) {
                        statement.setObject(1, recipient.recipientId());
                        statement.setObject(2, notice.noticeId());
                        statement.setObject(3, notice.institutionId());
                        statement.setString(4, recipient.subjectReference());
                        statement.setString(5, recipient.channel().name());
                        statement.setString(6, recipient.destination());
                        statement.setString(7, recipient.state().name());
                        statement.setInt(8, recipient.attempts());
                        statement.addBatch();
                    }
                    statement.executeBatch();
                }
                connection.commit();
            } catch (SQLException exception) {
                rollback(connection);
                if ("23505".equals(exception.getSQLState())) {
                    throw new NoticeException(NoticeException.Code.IDEMPOTENCY_CONFLICT, exception);
                }
                throw new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, exception);
            }
        } catch (SQLException exception) {
            throw new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, exception);
        }
    }

    @Override
    public void recordAttempt(UUID noticeId, UUID recipientId, DeliveryState state, int attempts,
                              String externalReference) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement statement = connection.prepareStatement(
                        "insert into delivery_attempts(attempt_id, notice_id, recipient_id, attempt_number, state, "
                                + "external_reference, created_at) values (?, ?, ?, ?, ?, ?, now())")) {
                    statement.setObject(1, UUID.randomUUID());
                    statement.setObject(2, noticeId);
                    statement.setObject(3, recipientId);
                    statement.setInt(4, attempts);
                    statement.setString(5, state.name());
                    statement.setString(6, externalReference);
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "update notice_recipients set state = ?, attempts = ?, external_reference = ? where notice_id = ? and recipient_id = ?")) {
                    statement.setString(1, state.name());
                    statement.setInt(2, attempts);
                    statement.setString(3, externalReference);
                    statement.setObject(4, noticeId);
                    statement.setObject(5, recipientId);
                    statement.executeUpdate();
                }
                updateNoticeState(connection, noticeId);
                connection.commit();
            } catch (SQLException exception) {
                rollback(connection);
                throw new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, exception);
            }
        } catch (SQLException exception) {
            throw new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, exception);
        }
    }

    private static void updateNoticeState(Connection connection, UUID noticeId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "update notices set state = case when exists (select 1 from notice_recipients where notice_id = ? and state = 'DLQ') then 'DLQ' "
                        + "when exists (select 1 from notice_recipients where notice_id = ? and state = 'FAILED') then 'PARTIAL' "
                        + "when not exists (select 1 from notice_recipients where notice_id = ? and state <> 'SENT') then 'SENT' else 'PENDING' end where notice_id = ?")) {
            statement.setObject(1, noticeId);
            statement.setObject(2, noticeId);
            statement.setObject(3, noticeId);
            statement.setObject(4, noticeId);
            statement.executeUpdate();
        }
    }

    @Override
    public void appendAudit(AuditEntry entry) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "insert into notice_audit(event_id, notice_id, institution_id, actor_reference, action, outcome, "
                        + "reason, correlation_id, traceparent, occurred_at, previous_integrity_hash, integrity_hash) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            statement.setObject(1, entry.eventId());
            statement.setObject(2, entry.noticeId());
            statement.setObject(3, entry.institutionId());
            statement.setString(4, entry.actorReference());
            statement.setString(5, entry.action());
            statement.setString(6, entry.outcome());
            statement.setString(7, entry.reason());
            statement.setObject(8, entry.correlationId());
            statement.setString(9, entry.traceparent());
            statement.setTimestamp(10, Timestamp.from(entry.occurredAt()));
            statement.setString(11, entry.previousIntegrityHash());
            statement.setString(12, entry.integrityHash());
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, exception);
        }
    }

    @Override
    public String latestIntegrityHash(UUID institutionId) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "select integrity_hash from notice_audit where institution_id = ? order by occurred_at desc, event_id desc limit 1")) {
            statement.setObject(1, institutionId);
            try (ResultSet results = statement.executeQuery()) {
                return results.next() ? results.getString(1) : "";
            }
        } catch (SQLException exception) {
            throw new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, exception);
        }
    }

    @Override
    public List<AuditEntry> searchAudit(UUID institutionId, int limit, int offset) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "select event_id, notice_id, institution_id, actor_reference, action, outcome, reason, "
                        + "correlation_id, traceparent, occurred_at, previous_integrity_hash, integrity_hash "
                        + "from notice_audit where institution_id = ? order by occurred_at desc, event_id desc "
                        + "limit ? offset ?")) {
            statement.setObject(1, institutionId);
            statement.setInt(2, limit);
            statement.setInt(3, offset);
            try (ResultSet results = statement.executeQuery()) {
                List<AuditEntry> entries = new ArrayList<>();
                while (results.next()) {
                    entries.add(new AuditEntry(results.getObject("event_id", UUID.class),
                            results.getObject("institution_id", UUID.class),
                            results.getObject("notice_id", UUID.class), results.getString("actor_reference"),
                            results.getString("action"), results.getString("outcome"), results.getString("reason"),
                            results.getObject("correlation_id", UUID.class), results.getString("traceparent"),
                            results.getTimestamp("occurred_at").toInstant(),
                            results.getString("previous_integrity_hash"), results.getString("integrity_hash")));
                }
                return entries;
            }
        } catch (SQLException exception) {
            throw new NoticeException(NoticeException.Code.STORAGE_UNAVAILABLE, exception);
        }
    }

    private static StoredNotice readNotice(Connection connection, ResultSet results) throws SQLException {
        UUID noticeId = results.getObject("notice_id", UUID.class);
        List<StoredRecipient> recipients = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "select recipient_id, subject_reference, channel, destination, state, attempts, external_reference "
                        + "from notice_recipients where notice_id = ? order by recipient_id")) {
            statement.setObject(1, noticeId);
            try (ResultSet recipientResults = statement.executeQuery()) {
                while (recipientResults.next()) {
                    recipients.add(new StoredRecipient(recipientResults.getObject("recipient_id", UUID.class),
                            recipientResults.getString("subject_reference"),
                            NoticeChannel.valueOf(recipientResults.getString("channel")),
                            recipientResults.getString("destination"),
                            DeliveryState.valueOf(recipientResults.getString("state")),
                            recipientResults.getInt("attempts"),
                            recipientResults.getString("external_reference")));
                }
            }
        }
        return new StoredNotice(noticeId, results.getObject("institution_id", UUID.class),
                results.getString("idempotency_key"), results.getString("fingerprint"),
                results.getString("template_name"), results.getInt("template_version"),
                results.getString("audience"), results.getString("subject"), results.getString("body"),
                NoticeState.valueOf(results.getString("state")), results.getObject("correlation_id", UUID.class),
                results.getString("traceparent"), results.getString("actor_reference"),
                results.getTimestamp("created_at").toInstant(), recipients);
    }

    private static void rollback(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // Preserve the original storage error.
        }
    }
}
