package com.subhrodip.placementportal.analytics;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JdbcAnalyticsStoreTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final AnalyticsScope SCOPE = new AnalyticsScope("synthetic-issuer", "synthetic-provider", null, true,
            "MFA_RECENT", "synthetic-source", "synthetic recovery", Set.of("platform-super-admin"));
    private static final Instant EVENT_TIME = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void persistsClaimsEffectsQuarantineAndRebuildDeletes() {
        FakeDatabase database = new FakeDatabase();
        JdbcAnalyticsStore store = new JdbcAnalyticsStore(database.dataSource());
        ProjectionEvent event = new ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION,
                EVENT_TIME, UUID.randomUUID(), Map.of("aggregateId", "synthetic"));
        assertTrue(store.claim(event));
        database.claimUpdateCount = 0;
        assertTrue(!store.claim(event));
        store.apply(INSTITUTION, "enrolment-total", BigDecimal.ONE, event);
        store.quarantine(event, "replay-test");
        assertTrue(store.claimReplay(event));
        store.apply(INSTITUTION, "enrolment-total", BigDecimal.ONE, event);
        assertEquals(BigDecimal.ONE, store.read(INSTITUTION, "enrolment-total", EVENT_TIME).value());
        store.clear(INSTITUTION);
        assertTrue(database.statements.stream().noneMatch(sql -> sql.startsWith("delete from analytics_events")));
        database.hasRow = false;
        assertEquals(BigDecimal.ZERO, store.read(INSTITUTION, "enrolment-total", EVENT_TIME).value());
    }

    @Test
    void readsNeverWhenProjectionHasNoRow() {
        FakeDatabase database = new FakeDatabase();
        database.hasRow = false;
        JdbcAnalyticsStore store = new JdbcAnalyticsStore(database.dataSource());
        assertEquals("NEVER", store.read(INSTITUTION, "enrolment-total", EVENT_TIME).freshness());
    }

    @Test
    void handlesProjectionWithNullEventTime() {
        FakeDatabase database = new FakeDatabase();
        database.nullTimestamp = true;
        JdbcAnalyticsStore store = new JdbcAnalyticsStore(database.dataSource());
        assertEquals("NEVER", store.read(INSTITUTION, "enrolment-total", EVENT_TIME).freshness());
    }

    @Test
    void translatesDatabaseFailuresAndExpiredClaims() {
        FakeDatabase database = new FakeDatabase();
        database.failUpdates = true;
        JdbcAnalyticsStore store = new JdbcAnalyticsStore(database.dataSource());
        ProjectionEvent event = new ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION,
                EVENT_TIME, UUID.randomUUID(), Map.of());
        assertThrows(AnalyticsException.class, () -> store.claim(event));
        ProjectionEvent invalidJson = new ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION,
                EVENT_TIME, UUID.randomUUID(), Map.of("aggregateId", new Object()));
        assertThrows(AnalyticsException.class, () -> store.claim(invalidJson));
        assertThrows(AnalyticsException.class,
                () -> store.apply(INSTITUTION, "enrolment-total", BigDecimal.ONE, event));
        assertThrows(AnalyticsException.class,
                () -> store.quarantine(event, "failure"));
        assertThrows(AnalyticsException.class,
                () -> store.clear(INSTITUTION));
        assertThrows(AnalyticsException.class, () -> store.claimReplay(event));
        assertThrows(AnalyticsException.class, () -> store.acknowledge(event));
        assertThrows(AnalyticsException.class, () -> store.rebuild(INSTITUTION, List.of()));
        assertThrows(AnalyticsException.class, () -> store.operation("REBUILD", INSTITUTION, null, SCOPE, "RUNNING"));

        FakeDatabase expired = new FakeDatabase();
        expired.processedUpdateCount = 0;
        JdbcAnalyticsStore expiredStore = new JdbcAnalyticsStore(expired.dataSource());
        assertThrows(AnalyticsException.class,
                () -> expiredStore.apply(INSTITUTION, "enrolment-total", BigDecimal.ONE, event));
    }

    @Test
    void translatesQueryFailure() {
        FakeDatabase database = new FakeDatabase();
        database.failQueries = true;
        JdbcAnalyticsStore store = new JdbcAnalyticsStore(database.dataSource());
        assertThrows(AnalyticsException.class,
                () -> store.read(INSTITUTION, "enrolment-total", EVENT_TIME));
    }

    @Test
    void recordsOperationAndRollsBackRebuildAndAcknowledgementFailures() {
        FakeDatabase database = new FakeDatabase();
        JdbcAnalyticsStore store = new JdbcAnalyticsStore(database.dataSource());
        ProjectionEvent event = new ProjectionEvent(UUID.randomUUID(), "student.enrolled", INSTITUTION,
                EVENT_TIME, UUID.randomUUID(), Map.of());
        store.operation("REBUILD", INSTITUTION, null, SCOPE, "RUNNING");
        store.operation("REPLAY", INSTITUTION, event, SCOPE, "DUPLICATE");
        store.acknowledge(event);
        store.rebuild(INSTITUTION, List.of(new AnalyticsStore.ProjectionEffect(event, "enrolment-total", BigDecimal.ONE)));
        store.rebuild(INSTITUTION, List.of(new AnalyticsStore.ProjectionEffect(event, null, null)));
        database.claimUpdateCount = 0;
        assertThrows(AnalyticsException.class, () -> store.rebuild(INSTITUTION,
                List.of(new AnalyticsStore.ProjectionEffect(event, "enrolment-total", BigDecimal.ONE))));
        database.processedUpdateCount = 0;
        assertThrows(AnalyticsException.class, () -> store.acknowledge(event));
        assertTrue(database.rollbacks >= 2);
    }

    @Test
    void atomicallyQuarantinesAndAuditsScopedEvents() {
        FakeDatabase database = new FakeDatabase();
        JdbcAnalyticsStore store = new JdbcAnalyticsStore(database.dataSource());
        ProjectionEvent event = new ProjectionEvent(UUID.randomUUID(), "unknown.event", INSTITUTION,
                EVENT_TIME, UUID.randomUUID(), Map.of());
        store.quarantineAndAudit(event, "UNKNOWN_EVENT_TYPE", SCOPE);
        assertTrue(database.statements.stream().anyMatch(sql -> sql.startsWith("insert into analytics_dlq")));
        assertTrue(database.statements.stream().anyMatch(sql -> sql.startsWith("insert into analytics_operation_audit")));
        store.quarantineAndAudit(event, "UNKNOWN_EVENT_TYPE", null);

        database.failUpdates = true;
        assertThrows(AnalyticsException.class,
                () -> store.quarantineAndAudit(event, "UNKNOWN_EVENT_TYPE", SCOPE));
        assertTrue(database.rollbacks > 0);
    }

    private static final class FakeDatabase {
        private final List<String> statements = new ArrayList<>();
        private int rollbacks;
        private boolean hasRow = true;
        private boolean failUpdates;
        private boolean failQueries;
        private int processedUpdateCount = 1;
        private int claimUpdateCount = 1;
        private boolean nullTimestamp;

        DataSource dataSource() {
            InvocationHandler handler = (proxy, method, args) -> {
                if (method.getName().equals("getConnection")) {
                    return connection();
                }
                return defaultValue(method.getReturnType());
            };
            return proxy(DataSource.class, handler);
        }

        private Connection connection() {
            return proxy(Connection.class, (proxy, method, args) -> {
                if (method.getName().equals("rollback")) {
                    rollbacks++;
                }
                if (method.getName().equals("prepareStatement")) {
                    return statement(args == null || args.length == 0 ? "" : String.valueOf(args[0]));
                }
                return defaultValue(method.getReturnType());
            });
        }

        private PreparedStatement statement(String sql) {
            statements.add(sql);
            return proxy(PreparedStatement.class, (proxy, method, args) -> {
                if (method.getName().equals("executeUpdate")) {
                    if (failUpdates) {
                        throw new SQLException("synthetic database outage");
                    }
                    if (sql.startsWith("insert into analytics_events")) {
                        return claimUpdateCount;
                    }
                    return sql.startsWith("update analytics_events set processed") ? processedUpdateCount : 1;
                }
                if (method.getName().equals("executeQuery")) {
                    if (failQueries) {
                        throw new SQLException("synthetic database outage");
                    }
                    if (sql.startsWith("select event_id from analytics_events")) {
                        return proxy(ResultSet.class, (rows, operation, parameters) -> defaultValue(operation.getReturnType()));
                    }
                    return resultSet();
                }
                return defaultValue(method.getReturnType());
            });
        }

        private ResultSet resultSet() {
            return proxy(ResultSet.class, new InvocationHandler() {
                private boolean first = true;

                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    if (method.getName().equals("next")) {
                        if (!hasRow || !first) {
                            return false;
                        }
                        first = false;
                        return true;
                    }
                    if (method.getName().equals("getBigDecimal")) {
                        return BigDecimal.ONE;
                    }
                    if (method.getName().equals("getTimestamp")) {
                        return nullTimestamp ? null : Timestamp.from(EVENT_TIME);
                    }
                    if (method.getName().equals("getObject")) {
                        return UUID.randomUUID();
                    }
                    return defaultValue(method.getReturnType());
                }
            });
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0F;
        }
        if (type == double.class) {
            return 0D;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
