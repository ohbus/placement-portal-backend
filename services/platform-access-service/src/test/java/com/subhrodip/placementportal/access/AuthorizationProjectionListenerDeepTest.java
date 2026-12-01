package com.subhrodip.placementportal.access;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.GovernedException;
import org.junit.jupiter.api.Test;
import io.micronaut.security.authentication.Authentication;

import javax.sql.DataSource;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthorizationProjectionListenerDeepTest {
    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void duplicateTerminalAndInFlightEventsNeverMutateRoles() {
        for (String status : List.of("PROCESSED", "DEAD_LETTERED", "PROCESSING", "RETRY_PENDING")) {
            Database db = new Database();
            db.status = status;
            db.processing = Timestamp.from(Instant.now());
            db.nextRetry = Timestamp.from(Instant.now().plusSeconds(3600));
            db.listener().roleChanged(payload());
            assertFalse(db.has("insert into roles"), status);
            assertEquals(1, db.commits, status);
        }
        Database missing = new Database();
        missing.rowExists = false;
        missing.listener().roleChanged(payload());
        assertFalse(missing.has("insert into roles"));
    }

    @Test
    void dueAndOrphanedClaimsResumeButStaleProcessingConsumesAttempt() {
        for (String status : List.of("RETRY_PENDING", "PROCESSING", "READY")) {
            Database db = new Database();
            db.status = status;
            db.listener().roleChanged(payload());
            assertTrue(db.has("insert into roles"), status);
            assertEquals(0, db.attemptIncrement, status);
        }
        Database stale = new Database();
        stale.status = "PROCESSING";
        stale.processing = Timestamp.from(Instant.now().minusSeconds(600));
        stale.listener().roleChanged(payload());
        assertEquals(1, stale.attemptIncrement);
        assertTrue(stale.has("insert into roles"));
        Database expiredRetry = new Database();
        expiredRetry.nextRetry = Timestamp.from(Instant.now().minusSeconds(60));
        expiredRetry.listener().roleChanged(payload());
        assertTrue(expiredRetry.has("insert into roles"));
    }

    @Test
    void exhaustedStaleClaimIsQuarantinedWithoutApplyingProjection() {
        Database db = new Database();
        db.status = "PROCESSING";
        db.processing = Timestamp.from(Instant.now().minusSeconds(600));
        db.attempts = 4;
        db.listener().roleChanged(payload());
        assertFalse(db.has("insert into roles"));
        assertTrue(db.has("replay_eligible=true"));
        assertTrue(db.has("insert into authorization_event_quarantine"));
        assertTrue(db.boundValues.contains(ErrorCatalog.RETRY_EXHAUSTED.code()));
    }

    @Test
    void conflictingPayloadOrTopicIsQuarantinedAndNeverApplied() {
        for (int conflict = 0; conflict < 3; conflict++) {
            Database db = new Database();
            if (conflict == 0) db.topic = "identity.permission.v1";
            if (conflict == 1) db.storedPayload = null;
            if (conflict == 2) db.storedPayload = "{}";
            db.listener().roleChanged(payload());
            assertFalse(db.has("insert into roles"));
            assertTrue(db.has("insert into authorization_event_quarantine"));
            assertTrue(db.boundValues.contains(ErrorCatalog.EVENT_CORRUPT.code()));
        }
    }

    @Test
    void lostClaimUpdateDoesNotApplyProjection() {
        Database db = new Database();
        db.resumeCount = 0;
        db.listener().roleChanged(payload());
        assertFalse(db.has("insert into roles"));
    }

    @Test
    void projectionFailuresArePersistedAndExhaustionIsQuarantined() {
        for (boolean exhausted : List.of(false, true)) {
            Database db = new Database();
            db.insertCount = 1;
            db.failSql = "insert into roles";
            db.failureStatus = exhausted ? "DEAD_LETTERED" : "RETRY_PENDING";
            GovernedException failure = assertThrows(GovernedException.class,
                    () -> db.listener().roleChanged(payload()));
            assertEquals(ErrorCatalog.DATABASE_UNAVAILABLE, failure.definition());
            assertTrue(db.has("returning retry_status"));
            assertEquals(exhausted, db.has("insert into authorization_event_quarantine"));
        }
    }

    @Test
    void runtimeProjectionFailureIsGovernedAndFailureStorageOutageFailsClosed() {
        Database db = new Database();
        db.insertCount = 1;
        db.runtimeFailure = true;
        db.failSql = "insert into roles";
        assertEquals(ErrorCatalog.EVENT_CORRUPT, assertThrows(GovernedException.class,
                () -> db.listener().roleChanged(payload())).definition());
        db.failFailureStorage = true;
        assertEquals(ErrorCatalog.DATABASE_UNAVAILABLE, assertThrows(GovernedException.class,
                () -> db.listener().roleChanged(payload())).definition());
    }

    @Test
    void retrySchedulerDispatchesStreamsAndDeadLettersCorruptOrUnknownRows() {
        for (String kind : List.of("role", "permission", "membership", "unknown")) {
            Database db = new Database();
            db.retryRows = List.of(Map.of("event_id", ID, "topic", "identity." + kind + ".v1",
                    "payload", kind.equals("role") ? payload() : "invalid"));
            db.listener().retryDueProjections();
            if (kind.equals("role")) assertTrue(db.has("insert into roles"));
            else assertTrue(db.has("insert into authorization_event_quarantine"));
        }
        Database lost = new Database();
        lost.deadLetterCount = 0;
        lost.retryRows = List.of(Map.of("event_id", ID, "topic", "unknown", "payload", "invalid"));
        lost.listener().retryDueProjections();
        assertFalse(lost.has("insert into authorization_event_quarantine"));
    }

    @Test
    void retrySelectionAndDeadLetterDatabaseFailuresAreGoverned() {
        for (String sql : List.of("select event_id, topic", "update inbox_events set attempts=least")) {
            Database db = new Database();
            db.failSql = sql;
            db.retryRows = List.of(Map.of("event_id", ID, "topic", "unknown", "payload", "invalid"));
            assertEquals(ErrorCatalog.DATABASE_UNAVAILABLE, assertThrows(GovernedException.class,
                    () -> db.listener().retryDueProjections()).definition());
        }
    }

    @Test
    void replayRejectsIneligibleMismatchedAndLostClaimsWithDeniedAudit() {
        for (String scenario : List.of("pending", "ineligible", "unknown", "wrong-id", "malformed", "lost")) {
            Database db = new Database();
            db.status = "DEAD_LETTERED";
            if (scenario.equals("pending")) db.status = "PROCESSED";
            if (scenario.equals("ineligible")) db.replayEligible = false;
            if (scenario.equals("unknown")) db.topic = "unknown";
            if (scenario.equals("wrong-id")) db.storedPayload = payload().replace(ID.toString(),
                    "00000000-0000-0000-0000-000000000999");
            if (scenario.equals("malformed")) db.storedPayload = "invalid";
            if (scenario.equals("lost")) db.replayClaimCount = 0;
            assertThrows(GovernedException.class, () -> replay(db));
            assertTrue(db.boundValues.contains("DENIED"), scenario);
            assertFalse(db.has("insert into roles"), scenario);
        }
    }

    @Test
    void replayAppliesAllStreamsAndRecordsSuccess() {
        for (String kind : List.of("role", "permission", "membership")) {
            Database db = new Database();
            db.status = "DEAD_LETTERED";
            db.topic = "identity." + kind + ".v1";
            ObjectNode event;
            try { event = (ObjectNode) MAPPER.readTree(payload()); }
            catch (Exception e) { throw new AssertionError(e); }
            event.put("type", "identity." + kind + ".changed").put("subject", kind);
            ObjectNode data = event.putObject("data");
            data.put("active", true);
            if (kind.equals("membership")) {
                data.put("principalId", ID.toString()).put("institutionId", ID.toString())
                        .put("roleId", ID.toString());
            } else if (kind.equals("permission")) {
                data.put("permissionId", ID.toString()).put("capability", "synthetic.read");
            } else data.put("roleId", ID.toString()).put("name", "synthetic");
            db.storedPayload = event.toString();
            replay(db);
            assertTrue(db.boundValues.contains("SUCCESS"), kind);
            assertTrue(db.has("retry_status='REPLAYED'"), kind);
        }
    }

    @Test
    void replaySqlAndRuntimeFailuresRollbackAndAuditDenial() {
        for (boolean runtime : List.of(false, true)) {
            Database db = new Database();
            db.status = "DEAD_LETTERED";
            db.failSql = "insert into roles";
            db.runtimeFailure = runtime;
            db.rollbackFailure = true;
            GovernedException failure = assertThrows(GovernedException.class, () -> replay(db));
            assertEquals(runtime ? ErrorCatalog.EVENT_CORRUPT : ErrorCatalog.DATABASE_UNAVAILABLE,
                    failure.definition());
            assertTrue(db.boundValues.contains("DENIED"));
        }
        Database auditOutage = new Database();
        auditOutage.status = "DEAD_LETTERED";
        auditOutage.replayEligible = false;
        auditOutage.failSql = "insert into audit_records";
        assertEquals(ErrorCatalog.DATABASE_UNAVAILABLE, assertThrows(GovernedException.class,
                () -> replay(auditOutage)).definition());
    }

    @Test
    void nullRetryPayloadsAndLostCorruptClaimsAreHandledDurably() {
        for (String topic : List.of("unknown", "identity.role.v1")) {
            Database db = new Database();
            Map<String, Object> row = new HashMap<>();
            row.put("event_id", ID); row.put("topic", topic); row.put("payload", null);
            db.retryRows = List.of(row);
            db.listener().retryDueProjections();
            assertTrue(db.has("insert into authorization_event_quarantine"));
        }
        Database lost = new Database();
        lost.deadLetterCount = 0;
        lost.retryRows = List.of(Map.of("event_id", ID, "topic", "identity.role.v1", "payload", "invalid"));
        lost.listener().retryDueProjections();
        assertFalse(lost.has("insert into authorization_event_quarantine"));
        lost.deadLetterCount = 1;
        lost.failSql = "update inbox_events set attempts=least";
        assertEquals(ErrorCatalog.DATABASE_UNAVAILABLE, assertThrows(GovernedException.class,
                () -> lost.listener().retryDueProjections()).definition());
    }

    @Test
    void retrySchedulerPropagatesDatabaseFailuresAndContainsGovernedCorruption() {
        for (boolean databaseFailure : List.of(false, true)) {
            Database db = new Database();
            db.insertCount = 1;
            db.retryRows = List.of(Map.of("event_id", ID, "topic", "identity.role.v1", "payload", payload()));
            db.failSql = "insert into roles";
            db.governedFailure = !databaseFailure;
            if (databaseFailure) assertEquals(ErrorCatalog.DATABASE_UNAVAILABLE,
                    assertThrows(GovernedException.class, () -> db.listener().retryDueProjections()).definition());
            else db.listener().retryDueProjections();
            assertTrue(db.has("returning retry_status"));
        }
    }

    @Test
    void mismatchedTenantUnknownEnvelopeAndInvalidDatesNeverProject() throws Exception {
        ObjectNode valid = (ObjectNode) MAPPER.readTree(payload());
        List<ObjectNode> malformed = new ArrayList<>();
        malformed.add(valid.deepCopy().put("unknown", true));
        malformed.add(valid.deepCopy().put("time", "2026-13-01T00:00:00Z"));
        malformed.add(valid.deepCopy().put("time", "yesterday"));
        malformed.add(valid.deepCopy().putNull("traceparent"));
        malformed.add(valid.deepCopy().put("traceparent", "malformed"));
        ObjectNode membership = valid.deepCopy().put("type", "identity.membership.changed")
                .put("subject", "membership");
        membership.putObject("data").put("principalId", ID.toString()).put("roleId", ID.toString())
                .put("institutionId", "00000000-0000-0000-0000-000000000999").put("active", true);
        Database tenant = new Database();
        tenant.listener().membershipChanged(membership.toString());
        assertFalse(tenant.has("insert into memberships"));
        assertTrue(tenant.has("insert into authorization_event_quarantine"));
        for (ObjectNode event : malformed) {
            Database db = new Database();
            db.listener().roleChanged(event.toString());
            assertFalse(db.has("insert into roles"));
            assertTrue(db.has("insert into authorization_event_quarantine"));
        }
    }

    @Test
    void jdbcCleanupFailuresArePersistedWithoutApplyingProjection() {
        for (String resource : List.of("claim-result", "claim-select", "claim-statement", "connection")) {
            Database db = new Database();
            db.closeFailure = resource;
            db.storedPayload = "invalid-json";
            assertThrows(GovernedException.class, () -> db.listener().roleChanged(payload()));
            assertTrue(db.has("returning retry_status"), resource);
            assertFalse(db.has("insert into roles"), resource);
        }
    }

    private static void replay(Database db) {
        Authentication admin = Authentication.build("synthetic-admin", List.of("platform-super-admin"),
                Map.of("iss", "https://synthetic-issuer", "mfa_assurance", "MFA_RECENT",
                        "mfa_assurance_source", "synthetic-test-only"));
        db.listener().replay(ID, admin, "synthetic replay", ID, null);
    }

    private static String payload() {
        ObjectNode event = MAPPER.createObjectNode();
        event.put("specversion", "1.0").put("id", ID.toString()).put("type", "identity.role.changed")
                .put("source", "synthetic").put("time", "2026-01-01T00:00:00Z").put("subject", "role")
                .put("schemaVersion", "v1").put("aggregateId", ID.toString()).put("institutionId", ID.toString())
                .put("actorId", "synthetic").put("correlationId", ID.toString()).put("causationId", ID.toString())
                .put("datacontenttype", "application/json");
        event.putObject("data").put("roleId", ID.toString()).put("name", "synthetic").put("active", false);
        return event.toString();
    }

    private static final class Database {
        final List<String> sqls = new ArrayList<>();
        final List<Object> boundValues = new ArrayList<>();
        String topic = "identity.role.v1";
        String storedPayload = payload();
        String status = "RETRY_PENDING";
        String failureStatus = "RETRY_PENDING";
        String failSql;
        String closeFailure;
        boolean runtimeFailure;
        boolean governedFailure;
        boolean failFailureStorage;
        boolean rowExists = true;
        boolean replayEligible = true;
        boolean rollbackFailure;
        int replayClaimCount = 1;
        Timestamp processing;
        Timestamp nextRetry;
        int insertCount;
        int resumeCount = 1;
        int deadLetterCount = 1;
        int attempts;
        int attemptIncrement = -1;
        int commits;
        List<Map<String, Object>> retryRows = List.of();

        boolean has(String fragment) { return sqls.stream().anyMatch(sql -> sql.contains(fragment)); }

        AuthorizationProjectionListener listener() {
            DataSource source = proxy(DataSource.class, (method, args) -> method.equals("getConnection")
                    ? connection() : null);
            return new AuthorizationProjectionListener(source, MAPPER,
                    new AuthorizationService(source, "synthetic-test-only"));
        }

        Connection connection() {
            return proxy(Connection.class, (method, args) -> {
                if (method.equals("prepareStatement")) {
                    String sql = (String) args[0];
                    return statement(sql);
                }
                if (method.equals("close") && "connection".equals(closeFailure)) throw new SQLException("synthetic close");
                if (method.equals("commit")) commits++;
                if (method.equals("rollback") && rollbackFailure) throw new SQLException("synthetic rollback");
                return null;
            });
        }

        PreparedStatement statement(String sql) {
            sqls.add(sql);
            Map<Integer, Object> parameters = new HashMap<>();
            return proxy(PreparedStatement.class, (method, args) -> {
                if (method.equals("close") && (("claim-statement".equals(closeFailure)
                        && sql.contains("on conflict (event_id, consumer) do nothing"))
                        || ("claim-select".equals(closeFailure)
                        && sql.startsWith("select topic, payload::text, retry_status, next_retry_at"))))
                    throw new SQLException("synthetic close");
                if (method.startsWith("set")) {
                    parameters.put((Integer) args[0], args[1]);
                    boundValues.add(args[1]);
                }
                if (method.equals("executeUpdate") || method.equals("executeQuery")) {
                    if (failSql != null && sql.contains(failSql)) {
                        if (governedFailure) throw new GovernedException(ErrorCatalog.EVENT_CORRUPT);
                        if (runtimeFailure) throw new IllegalStateException("synthetic failure");
                        throw new SQLException("synthetic failure");
                    }
                    if (failFailureStorage && sql.contains("returning retry_status")) throw new SQLException("synthetic");
                }
                if (method.equals("executeUpdate")) {
                    if (sql.contains("on conflict (event_id, consumer) do nothing")) return insertCount;
                    if (sql.contains("attempts=attempts+?")) {
                        attemptIncrement = (Integer) parameters.get(1);
                        return resumeCount;
                    }
                    if (sql.contains("attempts=least")) return deadLetterCount;
                    if (sql.contains("and retry_status='DEAD_LETTERED'")) return replayClaimCount;
                    return 1;
                }
                if (method.equals("executeQuery")) {
                    if (sql.contains("select event_id, topic")) return result(retryRows);
                    if (sql.contains("returning retry_status")) return result(List.of(Map.of("1", failureStatus)));
                    Map<String, Object> row = new HashMap<>();
                    row.put("replay_eligible", replayEligible);
                    row.put("topic", topic); row.put("payload", storedPayload); row.put("retry_status", status);
                    row.put("next_retry_at", nextRetry); row.put("processing_started_at", processing);
                    row.put("attempts", attempts); row.put("max_attempts", 5);
                    return result(rowExists ? List.of(row) : List.of());
                }
                return null;
            });
        }

        ResultSet result(List<Map<String, Object>> rows) {
            int[] index = {-1};
            return proxy(ResultSet.class, (method, args) -> {
                if (method.equals("close") && "claim-result".equals(closeFailure)) throw new SQLException("synthetic close");
                if (method.equals("next")) return ++index[0] < rows.size();
                if (method.startsWith("get")) return rows.get(index[0]).get(args[0].toString());
                return null;
            });
        }
    }

    private interface Call { Object invoke(String method, Object[] args) throws Exception; }

    private static <T> T proxy(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Object result = call.invoke(method.getName(), args);
            if (result != null || !method.getReturnType().isPrimitive()) return result;
            if (method.getReturnType() == boolean.class) return false;
            if (method.getReturnType() == int.class) return 0;
            if (method.getReturnType() == long.class) return 0L;
            return null;
        }));
    }
}
