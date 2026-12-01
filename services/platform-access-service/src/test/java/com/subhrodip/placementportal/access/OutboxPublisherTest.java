package com.subhrodip.placementportal.access;

import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OutboxPublisherTest {
    @Test
    void publishesEverySupportedTopicAndCommitsOnlyAcknowledgedRows() {
        AuditJdbcFixture jdbc = new AuditJdbcFixture();
        jdbc.queries.add(List.of(event("topology.institution.v1", 0, 3), event("topology.campus.v1", 0, 3),
                event("topology.relationship.v1", 0, 3)));
        jdbc.queries.add(List.of());
        List<String> methods = new ArrayList<>();
        PlatformEventProducer producer = AuditJdbcFixture.proxy(PlatformEventProducer.class, (proxy, method, args) -> {
            methods.add(method.getName());
            return acknowledgement();
        });
        new OutboxPublisher(jdbc.dataSource(), producer).publishAvailable();
        assertEquals(List.of("institutionCreated", "campusCreated", "relationshipCreated"), methods);
        assertEquals(3, jdbc.sql.stream().filter(sql -> sql.contains("published_at = now()")).count());
        assertTrue(jdbc.committed);
    }

    @Test
    void parksUnsupportedTopicsAndRecordsMalformedFailureWithoutRetry() {
        AuditJdbcFixture jdbc = new AuditJdbcFixture();
        jdbc.queries.add(List.of(event("unknown", 0, 3)));
        jdbc.queries.add(List.of());
        new OutboxPublisher(jdbc.dataSource(), null).publishAvailable();
        Map<Integer, Object> failure = jdbc.bindings.get(1);
        assertEquals("MALFORMED", failure.get(6));
        assertEquals(false, failure.get(7));
        assertEquals("DEAD_LETTER", failure.get(8));
        assertEquals("MISSING_CORRELATION_ID", jdbc.bindings.get(2).get(10));
        assertTrue(jdbc.committed);
    }

    @Test
    void retriesMissingAcknowledgementsUntilExhaustion() {
        for (int attempts : new int[]{0, 2}) {
            AuditJdbcFixture jdbc = new AuditJdbcFixture();
            Map<String, Object> event = event("topology.campus.v1", attempts, 3);
            event.put("correlation_id", UUID.randomUUID());
            jdbc.queries.add(List.of(event));
            jdbc.queries.add(List.of());
            PlatformEventProducer producer = AuditJdbcFixture.proxy(PlatformEventProducer.class, (proxy, method, args) -> null);
            new OutboxPublisher(jdbc.dataSource(), producer).publishAvailable();
            Map<Integer, Object> failure = jdbc.bindings.get(1);
            assertEquals(attempts + 1, failure.get(1));
            assertEquals(attempts == 0 ? "RETRYABLE" : "RETRY_EXHAUSTED", failure.get(6));
            assertEquals(attempts == 0, failure.get(7));
            assertEquals(attempts == 0 ? "RETRY_PENDING" : "DEAD_LETTER", failure.get(8));
            assertEquals(attempts == 0 ? 3 : 4, jdbc.sql.size());
            if (attempts > 0) assertEquals("NONE", jdbc.bindings.get(2).get(10));
        }
    }

    @Test
    void publishesDeadLetterPayloadWithEscapedAndNullableContext() {
        AuditJdbcFixture jdbc = new AuditJdbcFixture();
        jdbc.queries.add(List.of());
        Map<String, Object> deadLetter = deadLetter(0);
        deadLetter.put("correlation_id", UUID.randomUUID());
        deadLetter.put("original_topic", "synthetic\\\"topic");
        jdbc.queries.add(List.of(deadLetter));
        List<String> payloads = new ArrayList<>();
        PlatformEventProducer producer = AuditJdbcFixture.proxy(PlatformEventProducer.class, (proxy, method, args) -> {
            payloads.add((String) args[1]);
            return acknowledgement();
        });
        new OutboxPublisher(jdbc.dataSource(), producer).publishAvailable();
        assertTrue(payloads.get(0).contains("synthetic\\\\\\\"topic"));
        assertTrue(payloads.get(0).contains("\"traceparent\":null"));
        assertTrue(payloads.get(0).contains(deadLetter.get("correlation_id").toString()));
        assertTrue(jdbc.sql.get(2).contains("dlq_status = 'PUBLISHED'"));
    }

    @Test
    void boundsDeadLetterRetriesAndDoesNotCommitWhenDatabaseUnavailable() {
        for (int attempts : new int[]{0, 4}) {
            AuditJdbcFixture jdbc = new AuditJdbcFixture();
            jdbc.queries.add(List.of());
            jdbc.queries.add(List.of(deadLetter(attempts)));
            PlatformEventProducer producer = AuditJdbcFixture.proxy(PlatformEventProducer.class, (proxy, method, args) -> {
                throw new IllegalStateException("synthetic broker outage");
            });
            new OutboxPublisher(jdbc.dataSource(), producer).publishAvailable();
            assertEquals(attempts + 1, jdbc.bindings.get(2).get(1));
            assertEquals(attempts == 0 ? "PENDING" : "FAILED", jdbc.bindings.get(2).get(3));
        }
        AuditJdbcFixture jdbc = new AuditJdbcFixture();
        jdbc.fail = true;
        new OutboxPublisher(jdbc.dataSource(), null).publishAvailable();
        assertFalse(jdbc.committed);
    }

    private static Map<String, Object> event(String topic, int attempts, int maxAttempts) {
        Map<String, Object> event = new HashMap<>();
        event.put("event_id", UUID.randomUUID());
        event.put("topic", topic);
        event.put("event_key", "synthetic-key");
        event.put("payload", "{}");
        event.put("attempts", attempts);
        event.put("max_attempts", maxAttempts);
        return event;
    }

    private static Map<String, Object> deadLetter(int attempts) {
        Map<String, Object> row = event("topology.campus.v1", 3, 5);
        row.put("original_topic", "topology.campus.v1");
        row.put("failed_at", Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")));
        row.put("error_code", "SYNTHETIC");
        row.put("dlq_attempts", attempts);
        return row;
    }

    private static RecordMetadata acknowledgement() {
        return new RecordMetadata(new TopicPartition("synthetic-topic", 0), 0, 0, 0L, 0, 0);
    }
}
