package com.subhrodip.placementportal.runtime;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeMetadataTest {
    private static final UUID EVENT_ID = UUID.randomUUID();
    private static final UUID INSTITUTION_ID = UUID.randomUUID();
    private static final UUID CORRELATION_ID = UUID.randomUUID();
    private static final UUID AGGREGATE_ID = UUID.randomUUID();
    private static final UUID CAUSATION_ID = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final String HASH = "a".repeat(64);

    @Test
    void retryStateCoversValidationAndBackoffBranches() {
        assertInvalid(() -> new RetryState(-1, 2, NOW, null));
        assertInvalid(() -> new RetryState(0, 0, NOW, null));
        assertInvalid(() -> new RetryState(3, 2, NOW, null));
        assertInvalid(() -> new RetryState(0, 2, null, null));

        RetryState pending = new RetryState(0, 2, NOW, null);
        assertFalse(pending.exhausted());
        RetryState exhausted = pending.next(NOW, "DEPENDENCY_DOWN").next(NOW, "DEPENDENCY_DOWN");
        assertTrue(exhausted.exhausted());
        assertEquals(2, exhausted.attempt());
        assertEquals("DEPENDENCY_DOWN", exhausted.lastErrorCode());
        assertSame(exhausted, exhausted.next(NOW, "IGNORED"));

        RetryState capped = new RetryState(6, 8, NOW, null).next(NOW, "RETRY");
        assertEquals(7, capped.attempt());
        assertEquals(NOW.plusSeconds(60).getEpochSecond(), capped.nextAttemptAt().getEpochSecond());
    }

    @Test
    void idempotencyRecordCoversValidationAndImmutableResult() {
        assertInvalid(() -> new IdempotencyRecord(null, HASH, Map.of(), NOW));
        assertInvalid(() -> new IdempotencyRecord("short", HASH, Map.of(), NOW));
        assertInvalid(() -> new IdempotencyRecord("x".repeat(129), HASH, Map.of(), NOW));
        assertInvalid(() -> new IdempotencyRecord("valid-key", null, Map.of(), NOW));
        assertInvalid(() -> new IdempotencyRecord("valid-key", "bad", Map.of(), NOW));
        assertInvalid(() -> new IdempotencyRecord("valid-key", HASH, null, NOW));
        assertInvalid(() -> new IdempotencyRecord("valid-key", HASH, Map.of(), null));

        IdempotencyRecord record = new IdempotencyRecord("valid-key", HASH, Map.of("status", "CREATED"), NOW);
        assertEquals("CREATED", record.originalResult().get("status"));
        assertThrows(UnsupportedOperationException.class, () -> record.originalResult().put("x", "y"));
    }

    @Test
    void deliveryLedgerRejectsNullAndDeduplicates() {
        DeliveryLedger ledger = new DeliveryLedger();
        assertInvalid(() -> ledger.accept(null));
        assertTrue(ledger.accept(EVENT_ID));
        assertFalse(ledger.accept(EVENT_ID));
    }

    @Test
    void cloudEventAndCorrelationMetadataValidateTrustBoundaries() {
        assertInvalid(() -> new CorrelationContext(null, "trace", INSTITUTION_ID, "actor"));
        assertInvalid(() -> new CorrelationContext(CORRELATION_ID, "", INSTITUTION_ID, "actor"));
        CorrelationContext context = new CorrelationContext(CORRELATION_ID, "trace", INSTITUTION_ID, "actor");
        assertNotNull(context);

        assertInvalid(() -> new CloudEventEnvelope(null, "type", "source", NOW, "subject", "v1",
                AGGREGATE_ID, INSTITUTION_ID, "actor", CORRELATION_ID, CAUSATION_ID, Map.of()));
        assertInvalid(() -> new CloudEventEnvelope(EVENT_ID, "", "source", NOW, "subject", "v1",
                AGGREGATE_ID, INSTITUTION_ID, "actor", CORRELATION_ID, CAUSATION_ID, Map.of()));
        assertInvalid(() -> new CloudEventEnvelope(EVENT_ID, "type", "", NOW, "subject", "v1",
                AGGREGATE_ID, INSTITUTION_ID, "actor", CORRELATION_ID, CAUSATION_ID, Map.of()));
        assertInvalid(() -> new CloudEventEnvelope(EVENT_ID, "type", "source", null, "subject", "v1",
                AGGREGATE_ID, INSTITUTION_ID, "actor", CORRELATION_ID, CAUSATION_ID, Map.of()));
        assertInvalid(() -> new CloudEventEnvelope(EVENT_ID, "type", "source", NOW, "", "v1",
                AGGREGATE_ID, INSTITUTION_ID, "actor", CORRELATION_ID, CAUSATION_ID, Map.of()));
        assertInvalid(() -> new CloudEventEnvelope(EVENT_ID, "type", "source", NOW, "subject", "bad",
                AGGREGATE_ID, INSTITUTION_ID, "actor", CORRELATION_ID, CAUSATION_ID, Map.of()));
        assertInvalid(() -> new CloudEventEnvelope(EVENT_ID, "type", "source", NOW, "subject", "v1",
                null, INSTITUTION_ID, "actor", CORRELATION_ID, CAUSATION_ID, Map.of()));
        assertInvalid(() -> new CloudEventEnvelope(EVENT_ID, "type", "source", NOW, "subject", "v1",
                AGGREGATE_ID, null, "actor", CORRELATION_ID, CAUSATION_ID, Map.of()));
        assertInvalid(() -> new CloudEventEnvelope(EVENT_ID, "type", "source", NOW, "subject", "v1",
                AGGREGATE_ID, INSTITUTION_ID, "", CORRELATION_ID, CAUSATION_ID, Map.of()));
        assertInvalid(() -> new CloudEventEnvelope(EVENT_ID, "type", "source", NOW, "subject", "v1",
                AGGREGATE_ID, INSTITUTION_ID, "actor", null, CAUSATION_ID, Map.of()));
        assertInvalid(() -> new CloudEventEnvelope(EVENT_ID, "type", "source", NOW, "subject", "v1",
                AGGREGATE_ID, INSTITUTION_ID, "actor", CORRELATION_ID, null, Map.of()));
        assertInvalid(() -> new CloudEventEnvelope(EVENT_ID, "type", "source", NOW, "subject", "v1",
                AGGREGATE_ID, INSTITUTION_ID, "actor", CORRELATION_ID, CAUSATION_ID, null));

        CloudEventEnvelope event = new CloudEventEnvelope(EVENT_ID, "type", "source", NOW, "subject", "v1",
                AGGREGATE_ID, INSTITUTION_ID, "actor", CORRELATION_ID, CAUSATION_ID, Map.of("safe", true));
        assertThrows(UnsupportedOperationException.class, () -> event.data().put("unsafe", true));
    }

    @Test
    void inboxOutboxAndDlqMetadataValidate() {
        CorrelationContext context = new CorrelationContext(CORRELATION_ID, "trace", INSTITUTION_ID, "actor");
        assertInvalid(() -> new InboxMetadata(null, "consumer", NOW));
        assertInvalid(() -> new InboxMetadata(EVENT_ID, "", NOW));
        assertInvalid(() -> new InboxMetadata(EVENT_ID, "consumer", null));
        assertNotNull(new InboxMetadata(EVENT_ID, "consumer", NOW));

        assertInvalid(() -> new OutboxMetadata(null, "topic", 0, NOW, context));
        assertInvalid(() -> new OutboxMetadata(EVENT_ID, "", 0, NOW, context));
        assertInvalid(() -> new OutboxMetadata(EVENT_ID, "topic", -1, NOW, context));
        assertInvalid(() -> new OutboxMetadata(EVENT_ID, "topic", 0, null, context));
        assertInvalid(() -> new OutboxMetadata(EVENT_ID, "topic", 0, NOW, null));
        assertNotNull(new OutboxMetadata(EVENT_ID, "topic", 0, NOW, context));

        assertInvalid(() -> new DlqMetadata(null, "topic", 0, 0, 1, NOW, "ERROR", context));
        assertInvalid(() -> new DlqMetadata(EVENT_ID, "", 0, 0, 1, NOW, "ERROR", context));
        assertInvalid(() -> new DlqMetadata(EVENT_ID, "topic", -1, 0, 1, NOW, "ERROR", context));
        assertInvalid(() -> new DlqMetadata(EVENT_ID, "topic", 0, -1, 1, NOW, "ERROR", context));
        assertInvalid(() -> new DlqMetadata(EVENT_ID, "topic", 0, 0, 0, NOW, "ERROR", context));
        assertInvalid(() -> new DlqMetadata(EVENT_ID, "topic", 0, 0, 1, null, "ERROR", context));
        assertInvalid(() -> new DlqMetadata(EVENT_ID, "topic", 0, 0, 1, NOW, "", context));
        assertInvalid(() -> new DlqMetadata(EVENT_ID, "topic", 0, 0, 1, NOW, "ERROR", null));
        assertNotNull(new DlqMetadata(EVENT_ID, "topic", 0, 0, 1, NOW, "ERROR", context));
    }

    private static void assertInvalid(Runnable action) {
        assertThrows(IllegalArgumentException.class, action::run);
    }
}
