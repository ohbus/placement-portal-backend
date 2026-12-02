package com.subhrodip.placementportal.communication;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class JdbcNoticeRepositoryTest {
    private static final UUID INSTITUTION = UUID.randomUUID();

    @Test
    void persistsReadsAttemptsAndAuditWithInstitutionScopedQueries() {
        JdbcStub database = new JdbcStub();
        JdbcNoticeRepository repository = new JdbcNoticeRepository(database.dataSource());
        StoredNotice notice = notice();
        repository.insert(notice);

        assertEquals(notice.noticeId(), repository.findByIdempotency(INSTITUTION, "key").orElseThrow().noticeId());
        assertEquals(notice.noticeId(), repository.findById(INSTITUTION, notice.noticeId()).orElseThrow().noticeId());
        assertFalse(repository.findById(INSTITUTION, UUID.randomUUID()).isPresent());
        assertFalse(repository.replayRecorded(INSTITUTION, notice.noticeId(), "replay-key"));
        repository.recordReplay(INSTITUTION, notice.noticeId(), "replay-key");
        assertEquals(true, repository.replayRecorded(INSTITUTION, notice.noticeId(), "replay-key"));
        assertEquals(NoticeException.Code.IDEMPOTENCY_CONFLICT, assertThrows(NoticeException.class,
                () -> repository.recordReplay(INSTITUTION, notice.noticeId(), "replay-key")).code());
        StoredRecipient recipient = notice.recipients().getFirst();
        repository.recordAttempt(notice.noticeId(), recipient.recipientId(), DeliveryState.SENT, 1, "mailpit:1");
        assertEquals(DeliveryState.SENT, repository.findById(INSTITUTION, notice.noticeId()).orElseThrow()
                .recipients().getFirst().state());

        AuditEntry audit = new AuditEntry(UUID.randomUUID(), INSTITUTION, notice.noticeId(), "operator", "DELIVERY_SENT",
                "SUCCESS", "synthetic", notice.correlationId(), Instant.now(), "", "hash-1");
        repository.appendAudit(audit);
        assertEquals("hash-1", repository.latestIntegrityHash(INSTITUTION));
        assertEquals(1, repository.searchAudit(INSTITUTION, 10, 0).size());
    }

    @Test
    void storageFailuresBecomeGovernedErrors() {
        JdbcStub database = new JdbcStub();
        JdbcNoticeRepository repository = new JdbcNoticeRepository(database.dataSource());
        database.fail = true;
        assertEquals(NoticeException.Code.STORAGE_UNAVAILABLE, assertThrows(NoticeException.class,
                () -> repository.findById(INSTITUTION, UUID.randomUUID())).code());
        assertEquals(NoticeException.Code.STORAGE_UNAVAILABLE, assertThrows(NoticeException.class,
                () -> repository.replayRecorded(INSTITUTION, UUID.randomUUID(), "replay-key")).code());
        assertEquals(NoticeException.Code.STORAGE_UNAVAILABLE, assertThrows(NoticeException.class,
                () -> repository.recordReplay(INSTITUTION, UUID.randomUUID(), "replay-key")).code());
        assertEquals(NoticeException.Code.STORAGE_UNAVAILABLE, assertThrows(NoticeException.class,
                () -> repository.insert(notice())).code());
        assertEquals(NoticeException.Code.STORAGE_UNAVAILABLE, assertThrows(NoticeException.class,
                () -> repository.recordAttempt(UUID.randomUUID(), UUID.randomUUID(), DeliveryState.FAILED, 1, null)).code());
        assertEquals(NoticeException.Code.STORAGE_UNAVAILABLE, assertThrows(NoticeException.class,
                () -> repository.appendAudit(new AuditEntry(UUID.randomUUID(), INSTITUTION, UUID.randomUUID(), "operator",
                        "VIEW", "SUCCESS", "synthetic", UUID.randomUUID(), Instant.now(), "", "hash"))).code());
        assertEquals(NoticeException.Code.STORAGE_UNAVAILABLE, assertThrows(NoticeException.class,
                () -> repository.latestIntegrityHash(INSTITUTION)).code());
        assertEquals(NoticeException.Code.STORAGE_UNAVAILABLE, assertThrows(NoticeException.class,
                () -> repository.searchAudit(INSTITUTION, 10, 0)).code());
    }

    @Test
    void duplicateNoticeInsertIsAnIdempotencyConflict() {
        JdbcStub database = new JdbcStub();
        database.duplicateNotice = true;
        JdbcNoticeRepository repository = new JdbcNoticeRepository(database.dataSource());
        assertEquals(NoticeException.Code.IDEMPOTENCY_CONFLICT, assertThrows(NoticeException.class,
                () -> repository.insert(notice())).code());
    }

    private static StoredNotice notice() {
        UUID noticeId = UUID.randomUUID();
        return new StoredNotice(noticeId, INSTITUTION, "key", "fingerprint", "welcome", 1, "students", "Subject",
                "Body", NoticeState.PENDING, UUID.randomUUID(), "operator", Instant.now(), List.of(
                new StoredRecipient(UUID.randomUUID(), "student", NoticeChannel.EMAIL, "student@example.edu",
                        DeliveryState.PENDING, 0, null)));
    }

    private static final class JdbcStub {
        final Map<UUID, Map<String, Object>> notices = new HashMap<>();
        final List<Map<String, Object>> recipients = new ArrayList<>();
        final List<String> hashes = new ArrayList<>();
        final List<Map<String, Object>> audits = new ArrayList<>();
        final List<Map<String, Object>> replays = new ArrayList<>();
        boolean fail;
        boolean duplicateNotice;

        DataSource dataSource() {
            return proxy(DataSource.class, (proxy, method, args) -> method.getName().equals("getConnection")
                    ? connection() : defaultValue(method.getReturnType()));
        }

        private Connection connection() {
            return proxy(Connection.class, (proxy, method, args) -> {
                if (method.getName().equals("prepareStatement")) {
                    return statement((String) args[0]);
                }
                if (method.getName().equals("commit") || method.getName().equals("rollback")
                        || method.getName().equals("setAutoCommit")) {
                    if (fail && method.getName().equals("rollback")) {
                        throw new SQLException("rollback");
                    }
                    return null;
                }
                return defaultValue(method.getReturnType());
            });
        }

        private PreparedStatement statement(String sql) {
            Map<Integer, Object> parameters = new HashMap<>();
            return proxy(PreparedStatement.class, (proxy, method, args) -> {
                if (fail && (method.getName().equals("executeQuery") || method.getName().equals("executeUpdate")
                        || method.getName().equals("executeBatch"))) {
                    throw new SQLException("database");
                }
                if (method.getName().startsWith("set") && args != null && args.length > 1) {
                    parameters.put((Integer) args[0], args[1]);
                    return null;
                }
                return switch (method.getName()) {
                    case "executeQuery" -> resultSet(query(sql, parameters));
                    case "executeUpdate" -> update(sql, parameters);
                    case "executeBatch" -> new int[] { update(sql, parameters) };
                    case "addBatch" -> null;
                    default -> defaultValue(method.getReturnType());
                };
            });
        }

        private List<Map<String, Object>> query(String sql, Map<Integer, Object> parameters) {
            if (sql.startsWith("select integrity_hash")) {
                return hashes.isEmpty() ? List.of() : List.of(Map.of("integrity_hash", hashes.getLast()));
            }
            if (sql.contains("from notice_audit")) {
                UUID institution = (UUID) parameters.get(1);
                return audits.stream().filter(row -> row.get("institution_id").equals(institution)).toList();
            }
            if (sql.contains("notice_replays")) {
                UUID institution = (UUID) parameters.get(1);
                UUID noticeId = (UUID) parameters.get(2);
                String key = (String) parameters.get(3);
                return replays.stream().filter(row -> row.get("institution_id").equals(institution)
                        && row.get("notice_id").equals(noticeId) && row.get("idempotency_key").equals(key)).toList();
            }
            if (sql.contains("notice_recipients")) {
                UUID noticeId = (UUID) parameters.get(1);
                return recipients.stream().filter(row -> row.get("notice_id").equals(noticeId)).toList();
            }
            UUID institution = (UUID) parameters.get(1);
            Object value = parameters.get(2);
            return notices.values().stream().filter(row -> row.get("institution_id").equals(institution)
                    && (sql.contains("idempotency_key") ? row.get("idempotency_key").equals(value)
                    : row.get("notice_id").equals(value))).toList();
        }

        private int update(String sql, Map<Integer, Object> parameters) throws SQLException {
            if (sql.startsWith("insert into notices")) {
                if (duplicateNotice) {
                    throw new SQLException("duplicate", "23505");
                }
                Map<String, Object> row = new HashMap<>();
                row.put("notice_id", parameters.get(1));
                row.put("institution_id", parameters.get(2));
                row.put("idempotency_key", parameters.get(3));
                row.put("fingerprint", parameters.get(4));
                row.put("template_name", parameters.get(5));
                row.put("template_version", parameters.get(6));
                row.put("audience", parameters.get(7));
                row.put("subject", parameters.get(8));
                row.put("body", parameters.get(9));
                row.put("state", parameters.get(10));
                row.put("correlation_id", parameters.get(11));
                row.put("traceparent", parameters.get(12));
                row.put("actor_reference", parameters.get(13));
                row.put("created_at", parameters.get(14));
                notices.put((UUID) parameters.get(1), row);
            } else if (sql.startsWith("insert into notice_recipients")) {
                Map<String, Object> row = new HashMap<>();
                row.put("recipient_id", parameters.get(1));
                row.put("notice_id", parameters.get(2));
                row.put("institution_id", parameters.get(3));
                row.put("subject_reference", parameters.get(4));
                row.put("channel", parameters.get(5));
                row.put("destination", parameters.get(6));
                row.put("state", parameters.get(7));
                row.put("attempts", parameters.get(8));
                recipients.add(row);
            } else if (sql.startsWith("insert into delivery_attempts")) {
                return 1;
            } else if (sql.startsWith("update notice_recipients")) {
                UUID noticeId = (UUID) parameters.get(4);
                UUID recipientId = (UUID) parameters.get(5);
                recipients.stream().filter(row -> row.get("notice_id").equals(noticeId)
                        && row.get("recipient_id").equals(recipientId)).forEach(row -> {
                    row.put("state", parameters.get(1));
                    row.put("attempts", parameters.get(2));
                    row.put("external_reference", parameters.get(3));
                });
            } else if (sql.startsWith("insert into notice_audit")) {
                hashes.add((String) parameters.get(12));
                Map<String, Object> row = new HashMap<>();
                row.put("event_id", parameters.get(1));
                row.put("notice_id", parameters.get(2));
                row.put("institution_id", parameters.get(3));
                row.put("actor_reference", parameters.get(4));
                row.put("action", parameters.get(5));
                row.put("outcome", parameters.get(6));
                row.put("reason", parameters.get(7));
                row.put("correlation_id", parameters.get(8));
                row.put("traceparent", parameters.get(9));
                row.put("occurred_at", parameters.get(10));
                row.put("previous_integrity_hash", parameters.get(11));
                row.put("integrity_hash", parameters.get(12));
                audits.add(row);
            } else if (sql.startsWith("insert into notice_replays")) {
                Map<String, Object> row = new HashMap<>();
                row.put("institution_id", parameters.get(1));
                row.put("notice_id", parameters.get(2));
                row.put("idempotency_key", parameters.get(3));
                if (replays.stream().anyMatch(existing -> existing.equals(row))) {
                    throw new SQLException("duplicate", "23505");
                }
                replays.add(row);
            }
            return 1;
        }

        private static ResultSet resultSet(List<Map<String, Object>> rows) {
            return proxy(ResultSet.class, new ResultHandler(rows));
        }

        private static <T> T proxy(Class<T> type, InvocationHandler handler) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler));
        }

        private static Object defaultValue(Class<?> type) {
            if (!type.isPrimitive()) return null;
            if (type == boolean.class) return false;
            if (type == int.class) return 0;
            if (type == long.class) return 0L;
            return null;
        }
    }

    private static final class ResultHandler implements InvocationHandler {
        private final List<Map<String, Object>> rows;
        private int index = -1;

        private ResultHandler(List<Map<String, Object>> rows) {
            this.rows = rows;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getName().equals("next")) return ++index < rows.size();
            if (method.getName().equals("close")) return null;
            if (index < 0 || index >= rows.size()) return JdbcStub.defaultValue(method.getReturnType());
            Object value = args[0] instanceof Integer && args[0].equals(1)
                    ? rows.get(index).values().iterator().next() : rows.get(index).get(args[0]);
            if (method.getName().equals("getInt")) return ((Number) value).intValue();
            if (method.getName().equals("getTimestamp") && value instanceof Instant instant) {
                return Timestamp.from(instant);
            }
            if (method.getName().equals("getObject") && args.length == 2) return value;
            return value;
        }
    }
}
