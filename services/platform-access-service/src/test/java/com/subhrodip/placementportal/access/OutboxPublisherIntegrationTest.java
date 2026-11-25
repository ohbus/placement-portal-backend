package com.subhrodip.placementportal.access;

import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class OutboxPublisherIntegrationTest {
    private static final UUID CORRELATION_ID = UUID.fromString("00000000-0000-0000-0000-000000000010");
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Test
    void requiresBrokerAcknowledgementBeforeMarkingPublished() throws Exception {
        try (PostgreSQLContainer<?> postgres = startPostgres()) {
            PGSimpleDataSource dataSource = migrate(postgres);
            UUID eventId = UUID.randomUUID();
            AtomicInteger publishCalls = new AtomicInteger();
            PlatformEventProducer producer = producer((proxy, method, arguments) -> {
                if (method.getName().equals("campusCreated")) {
                    publishCalls.incrementAndGet();
                    return null;
                }
                return acknowledgement("platform.events.v1.dlq");
            });
            insertOutbox(dataSource, eventId, "topology.campus.v1", 3, "{}", CORRELATION_ID, TRACEPARENT);

            new OutboxPublisher(dataSource, producer).publishAvailable();

            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("select published_at, attempts, retry_status "
                         + "from outbox_events where event_id = '" + eventId + "'")) {
                assertTrue(result.next());
                assertNull(result.getTimestamp("published_at"));
                assertEquals(1, result.getInt("attempts"));
                assertEquals("RETRY_PENDING", result.getString("retry_status"));
            }
            assertEquals(1, publishCalls.get());
        }
    }

    @Test
    void stopsAfterBoundedRetryLimit() throws Exception {
        try (PostgreSQLContainer<?> postgres = startPostgres()) {
            PGSimpleDataSource dataSource = migrate(postgres);
            UUID eventId = UUID.randomUUID();
            AtomicInteger publishCalls = new AtomicInteger();
            PlatformEventProducer producer = producer((proxy, method, arguments) -> {
                if (method.getName().equals("campusCreated")) {
                    publishCalls.incrementAndGet();
                    throw new RuntimeException("synthetic broker outage");
                }
                return acknowledgement("platform.events.v1.dlq");
            });
            insertOutbox(dataSource, eventId, "topology.campus.v1", 2, "{}", CORRELATION_ID, TRACEPARENT);
            OutboxPublisher publisher = new OutboxPublisher(dataSource, producer);

            publisher.publishAvailable();
            makeAvailable(dataSource, eventId);
            publisher.publishAvailable();
            makeAvailable(dataSource, eventId);
            publisher.publishAvailable();

            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("select attempts, retryable, retry_status, published_at "
                         + "from outbox_events where event_id = '" + eventId + "'")) {
                assertTrue(result.next());
                assertEquals(2, result.getInt("attempts"));
                assertFalse(result.getBoolean("retryable"));
                assertEquals("DEAD_LETTER", result.getString("retry_status"));
                assertNull(result.getTimestamp("published_at"));
            }
            assertEquals(2, publishCalls.get());
        }
    }

    @Test
    void publishesDlqAfterExhaustionAndPreservesOriginalRowAndContext() throws Exception {
        try (PostgreSQLContainer<?> postgres = startPostgres()) {
            PGSimpleDataSource dataSource = migrate(postgres);
            UUID eventId = UUID.randomUUID();
            AtomicReference<String> dlqPayload = new AtomicReference<>();
            PlatformEventProducer producer = producer((proxy, method, arguments) -> {
                if (method.getName().equals("campusCreated")) {
                    throw new RuntimeException("synthetic broker outage");
                }
                if (method.getName().equals("deadLetter")) {
                    dlqPayload.set((String) arguments[1]);
                    return acknowledgement("platform.events.v1.dlq");
                }
                return acknowledgement("platform.events.v1.dlq");
            });
            insertOutbox(dataSource, eventId, "topology.campus.v1", 1, "{\"value\":\"original\"}",
                    CORRELATION_ID, TRACEPARENT);

            new OutboxPublisher(dataSource, producer).publishAvailable();

            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("select o.topic, o.event_key, o.payload::text, "
                         + "o.correlation_id, o.traceparent, d.original_topic, d.payload::text as dlq_payload, "
                         + "d.max_attempts, d.dlq_status from outbox_events o "
                         + "join outbox_dead_letters d on d.event_id = o.event_id where o.event_id = '" + eventId + "'")) {
                assertTrue(result.next());
                assertEquals("topology.campus.v1", result.getString("topic"));
                assertEquals(eventId.toString(), result.getString("event_key"));
                assertEquals("{\"value\":\"original\"}", result.getString("payload").replace(" ", ""));
                assertEquals(CORRELATION_ID, result.getObject("correlation_id", UUID.class));
                assertEquals(TRACEPARENT, result.getString("traceparent"));
                assertEquals("topology.campus.v1", result.getString("original_topic"));
                assertEquals("{\"value\":\"original\"}", result.getString("dlq_payload").replace(" ", ""));
                assertEquals(1, result.getInt("max_attempts"));
                assertEquals("PUBLISHED", result.getString("dlq_status"));
            }
            assertNotNull(dlqPayload.get());
            assertTrue(dlqPayload.get().contains(CORRELATION_ID.toString()));
            assertTrue(dlqPayload.get().contains(TRACEPARENT));
            assertTrue(dlqPayload.get().contains("original"));
        }
    }

    @Test
    void quarantinesTerminalDlqWhenCorrelationIsMissing() throws Exception {
        try (PostgreSQLContainer<?> postgres = startPostgres()) {
            PGSimpleDataSource dataSource = migrate(postgres);
            UUID eventId = UUID.randomUUID();
            AtomicReference<String> dlqPayload = new AtomicReference<>();
            PlatformEventProducer producer = producer((proxy, method, arguments) -> {
                if (method.getName().equals("campusCreated")) {
                    throw new RuntimeException("synthetic broker outage");
                }
                if (method.getName().equals("deadLetter")) {
                    dlqPayload.set((String) arguments[1]);
                }
                return acknowledgement("platform.events.v1.dlq");
            });
            insertOutbox(dataSource, eventId, "topology.campus.v1", 1, "{\"value\":\"quarantine\"}",
                    null, TRACEPARENT);

            new OutboxPublisher(dataSource, producer).publishAvailable();

            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("select correlation_id, quarantine_reason, dlq_status "
                         + "from outbox_dead_letters where event_id = '" + eventId + "'")) {
                assertTrue(result.next());
                assertNull(result.getObject("correlation_id"));
                assertEquals("MISSING_CORRELATION_ID", result.getString("quarantine_reason"));
                assertEquals("PUBLISHED", result.getString("dlq_status"));
            }
            assertNotNull(dlqPayload.get());
            assertTrue(dlqPayload.get().contains("\"correlationId\":null"));
            assertTrue(dlqPayload.get().contains("MISSING_CORRELATION_ID"));
        }
    }

    private static PostgreSQLContainer<?> startPostgres() {
        assumeTrue("true".equalsIgnoreCase(System.getProperty("TESTCONTAINERS_ENABLED",
                        System.getenv("TESTCONTAINERS_ENABLED"))),
                "set TESTCONTAINERS_ENABLED=true to run Docker-backed integration coverage");
        PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");
        postgres.start();
        return postgres;
    }

    private static PGSimpleDataSource migrate(PostgreSQLContainer<?> postgres) {
        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .load()
                .migrate();
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setURL(postgres.getJdbcUrl());
        dataSource.setUser(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        return dataSource;
    }

    private static void insertOutbox(PGSimpleDataSource dataSource, UUID eventId, String topic, int maxAttempts,
                                     String payload, UUID correlationId, String traceparent) throws Exception {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("insert into outbox_events(event_id, topic, event_key, "
                     + "payload, attempts, available_at, correlation_id, traceparent, retryable, max_attempts, "
                     + "retry_status) values (?, ?, ?, cast(? as jsonb), 0, now(), ?, ?, true, ?, 'PENDING')")) {
            statement.setObject(1, eventId);
            statement.setString(2, topic);
            statement.setString(3, eventId.toString());
            statement.setString(4, payload);
            statement.setObject(5, correlationId);
            statement.setString(6, traceparent);
            statement.setInt(7, maxAttempts);
            statement.executeUpdate();
        }
    }

    private static void makeAvailable(PGSimpleDataSource dataSource, UUID eventId) throws Exception {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("update outbox_events set available_at = now() "
                     + "where event_id = ?")) {
            statement.setObject(1, eventId);
            statement.executeUpdate();
        }
    }

    private static PlatformEventProducer producer(InvocationHandler handler) {
        return (PlatformEventProducer) Proxy.newProxyInstance(
                OutboxPublisherIntegrationTest.class.getClassLoader(),
                new Class<?>[]{PlatformEventProducer.class}, handler);
    }

    private static RecordMetadata acknowledgement(String topic) {
        return new RecordMetadata(new TopicPartition(topic, 0), 0, 0, 0L, 0, 0);
    }
}
