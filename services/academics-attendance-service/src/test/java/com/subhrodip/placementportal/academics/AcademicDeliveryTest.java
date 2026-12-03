package com.subhrodip.placementportal.academics;

import org.apache.kafka.clients.producer.RecordMetadata;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AcademicDeliveryTest {
    private static final UUID EVENT = UUID.randomUUID();
    private static final UUID INSTITUTION = UUID.randomUUID();

    @Test
    void publishesOutboxAndRecordsDeliveryMetric() {
        FakeJdbc jdbc = new FakeJdbc();
        AcademicEventProducer producer = producer(false, false);
        new AcademicOutboxPublisher(jdbc.dataSource(), producer).publishAvailable();
        assertEquals(1, jdbc.updates);
        assertEquals(1, jdbc.commits);
    }

    @Test
    void retriesOutboxWhenBrokerFailsAndDoesNotAbortBatch() {
        FakeJdbc jdbc = new FakeJdbc();
        new AcademicOutboxPublisher(jdbc.dataSource(), producer(true, false)).publishAvailable();
        assertEquals(1, jdbc.updates);
        assertEquals(1, jdbc.commits);
    }

    @Test
    void treatsMissingBrokerAcknowledgementAsRetryable() {
        FakeJdbc jdbc = new FakeJdbc();
        new AcademicOutboxPublisher(jdbc.dataSource(), producer(false, true)).publishAvailable();
        assertEquals(1, jdbc.updates);
    }

    @Test
    void recordsStorageFailureWithoutThrowingFromScheduledPoll() {
        FakeJdbc jdbc = new FakeJdbc();
        jdbc.failConnection = true;
        new AcademicOutboxPublisher(jdbc.dataSource(), producer(false, false)).publishAvailable();
        assertEquals(0, jdbc.commits);
    }

    @Test
    void inboxProcessesOnceAndSuppressesCompletedDuplicate() {
        FakeJdbc jdbc = new FakeJdbc();
        AcademicInboxProcessor processor = new AcademicInboxProcessor(jdbc.dataSource());
        int[] deliveries = {0};
        processor.process(EVENT, INSTITUTION, "attendance.marked", "{}", (event, institution, type, payload) -> deliveries[0]++);
        jdbc.noClaim = true;
        processor.process(EVENT, INSTITUTION, "attendance.marked", "{}", (event, institution, type, payload) -> deliveries[0]++);
        assertEquals(1, deliveries[0]);
    }

    @Test
    void inboxRejectsEventIdReuseAcrossInstitutions() {
        FakeJdbc jdbc = new FakeJdbc();
        jdbc.noClaim = true;
        jdbc.inboxIdentityMismatch = true;
        AcademicInboxProcessor processor = new AcademicInboxProcessor(jdbc.dataSource());
        assertThrows(AcademicException.class, () -> processor.process(EVENT, INSTITUTION, "attendance.marked", "{}",
                (event, institution, type, payload) -> { }));
    }

    @Test
    void inboxMovesFailedNotificationToRetryStateAndPropagatesFailure() {
        FakeJdbc jdbc = new FakeJdbc();
        AcademicInboxProcessor processor = new AcademicInboxProcessor(jdbc.dataSource());
        assertThrows(IllegalStateException.class, () -> processor.process(EVENT, INSTITUTION, "attendance.marked", "{}",
                (event, institution, type, payload) -> { throw new IllegalStateException("mail unavailable"); }));
        assertEquals(2, jdbc.updates);
    }

    @Test
    void inboxRejectsInvalidInputAndDatabaseFailure() {
        AcademicInboxProcessor processor = new AcademicInboxProcessor(new FakeJdbc().dataSource());
        assertThrows(AcademicException.class, () -> processor.process(null, INSTITUTION, "event", "{}", (e, i, t, p) -> { }));
        FakeJdbc jdbc = new FakeJdbc();
        jdbc.failConnection = true;
        AcademicInboxProcessor failing = new AcademicInboxProcessor(jdbc.dataSource());
        assertThrows(AcademicException.class, () -> failing.process(EVENT, INSTITUTION, "event", "{}", (e, i, t, p) -> { }));
    }

    private static AcademicEventProducer producer(boolean fail, boolean nullAck) {
        return new AcademicEventProducer() {
            @Override
            public RecordMetadata publish(String aggregateId, String payload) {
                if (fail) throw new IllegalStateException("broker unavailable");
                return nullAck ? null : new RecordMetadata(null, 0, 0, 0, 0, 0);
            }

            @Override
            public RecordMetadata deadLetter(String aggregateId, String payload) {
                return new RecordMetadata(null, 0, 0, 0, 0, 0);
            }
        };
    }

    private static final class FakeJdbc {
        boolean noClaim;
        boolean inboxIdentityMismatch;
        boolean failConnection;
        int updates;
        int commits;
        String sql;

        DataSource dataSource() {
            return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class[]{DataSource.class},
                    (proxy, method, args) -> {
                        if ("getConnection".equals(method.getName())) {
                            if (failConnection) throw new SQLException("database unavailable");
                            return connection();
                        }
                        return defaultValue(method.getReturnType());
                    });
        }

        private Connection connection() {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class[]{Connection.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "prepareStatement" -> { sql = String.valueOf(args[0]); yield statement(); }
                        case "commit" -> { commits++; yield null; }
                        case "rollback", "close", "setAutoCommit" -> null;
                        default -> defaultValue(method.getReturnType());
                    });
        }

        private PreparedStatement statement() {
            return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(), new Class[]{PreparedStatement.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "executeQuery" -> rows();
                        case "executeUpdate" -> { updates++; yield sql.contains("insert into academic_inbox") && noClaim ? 0 : 1; }
                        case "close" -> null;
                        default -> defaultValue(method.getReturnType());
                    });
        }

        private ResultSet rows() {
            boolean[] first = {true};
            return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class[]{ResultSet.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "next" -> {
                            boolean value = first[0];
                            first[0] = false;
                            yield value;
                        }
                        case "getObject" -> args != null && args.length == 2 ? UUID.randomUUID()
                                : (sql.startsWith("select institution_id")
                                ? (inboxIdentityMismatch ? UUID.randomUUID() : INSTITUTION) : UUID.randomUUID());
                        case "getString" -> sql.startsWith("select institution_id") ? "attendance.marked" : "{}";
                        case "getBoolean" -> !inboxIdentityMismatch;
                        case "getInt" -> 0;
                        case "close" -> null;
                        default -> defaultValue(method.getReturnType());
                    });
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0D;
        if (type == float.class) return 0F;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0';
        return null;
    }
}
