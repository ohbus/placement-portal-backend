package com.subhrodip.placementportal.runtime

import java.time.Instant
import java.util.UUID
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.*

class RuntimeMetadataTest {
    private val eventId = UUID.randomUUID(); private val institutionId = UUID.randomUUID(); private val correlationId = UUID.randomUUID()
    private val aggregateId = UUID.randomUUID(); private val causationId = UUID.randomUUID(); private val now = Instant.parse("2026-01-01T00:00:00Z")
    private val hash = "a".repeat(64)

    @Test fun retryStateCoversValidationAndBackoffBranches() {
        assertInvalid { RetryState(-1, 2, now, null) }; assertInvalid { RetryState(0, 0, now, null) }; assertInvalid { RetryState(3, 2, now, null) }; assertInvalid { RetryState(0, 2, null!!, null) }
        val pending = RetryState(0, 2, now, null); assertFalse(pending.exhausted()); assertNull(pending.lastErrorCode()); assertEquals(0, pending.attempt()); assertEquals(2, pending.maxAttempts()); assertEquals(now, pending.nextAttemptAt())
        val firstRetry = pending.next(now, "DEPENDENCY_DOWN"); assertEquals(1, firstRetry.attempt()); assertEquals(now.plusSeconds(1), firstRetry.nextAttemptAt())
        val exhausted = firstRetry.next(now, "DEPENDENCY_DOWN")
        assertTrue(exhausted.exhausted()); assertEquals(2, exhausted.attempt); assertEquals("DEPENDENCY_DOWN", exhausted.lastErrorCode()); assertSame(exhausted, exhausted.next(now, "IGNORED"))
        val capped = RetryState(6, 8, now, null).next(now, "RETRY"); assertEquals(7, capped.attempt); assertEquals(now.plusSeconds(60), capped.nextAttemptAt)
    }

    @Test fun idempotencyRecordCoversValidationAndImmutableResult() {
        assertInvalid { IdempotencyRecord(null!!, hash, emptyMap(), now) }; assertInvalid { IdempotencyRecord("short", hash, emptyMap(), now) }; assertInvalid { IdempotencyRecord("x".repeat(129), hash, emptyMap(), now) }; assertInvalid { IdempotencyRecord("valid-key", null!!, emptyMap(), now) }; assertInvalid { IdempotencyRecord("valid-key", "bad", emptyMap(), now) }; assertInvalid { IdempotencyRecord("valid-key", hash, null!!, now) }; assertInvalid { IdempotencyRecord("valid-key", hash, emptyMap(), null!!) }
        val record = IdempotencyRecord("valid-key", hash, mapOf("status" to "CREATED"), now); assertEquals("valid-key", record.key()); assertEquals(hash, record.intentHash()); assertEquals("CREATED", record.originalResult()["status"]); assertEquals(now, record.createdAt()); assertThrows(UnsupportedOperationException::class.java) { (record.originalResult as MutableMap)["x"] = "y" }
    }

    @Test fun deliveryLedgerRejectsNullAndDeduplicates() { val ledger = DeliveryLedger(); assertInvalid { ledger.accept(null!!) }; assertTrue(ledger.accept(eventId)); assertFalse(ledger.accept(eventId)) }

    @Test fun cloudEventAndCorrelationMetadataValidateTrustBoundaries() {
        assertInvalid { CorrelationContext(null!!, "trace", institutionId, "actor") }; assertInvalid { CorrelationContext(correlationId, "", institutionId, "actor") }
        val context = CorrelationContext(correlationId, "trace", institutionId, "actor"); assertEquals(correlationId, context.correlationId()); assertEquals("trace", context.traceparent()); assertEquals(institutionId, context.institutionId()); assertEquals("actor", context.actorId())
        val unscopedContext = CorrelationContext(correlationId, "trace", null, null); assertNull(unscopedContext.institutionId()); assertNull(unscopedContext.actorId())
        assertInvalid { CloudEventEnvelope(null!!, "type", "source", now, "subject", "v1", aggregateId, institutionId, "actor", correlationId, causationId, emptyMap()) }
        assertInvalid { CloudEventEnvelope(eventId, "", "source", now, "subject", "v1", aggregateId, institutionId, "actor", correlationId, causationId, emptyMap()) }
        assertInvalid { CloudEventEnvelope(eventId, "type", "", now, "subject", "v1", aggregateId, institutionId, "actor", correlationId, causationId, emptyMap()) }
        assertInvalid { CloudEventEnvelope(eventId, "type", "source", now, "", "v1", aggregateId, institutionId, "actor", correlationId, causationId, emptyMap()) }
        assertInvalid { CloudEventEnvelope(eventId, "type", "source", now, "subject", "bad", aggregateId, institutionId, "actor", correlationId, causationId, emptyMap()) }
        assertInvalid { CloudEventEnvelope(eventId, "type", "source", now, "subject", "v1", null!!, institutionId, "actor", correlationId, causationId, emptyMap()) }
        assertInvalid { CloudEventEnvelope(eventId, "type", "source", now, "subject", "v1", aggregateId, institutionId, "", correlationId, causationId, emptyMap()) }
        val event = CloudEventEnvelope(eventId, "type", "source", now, "subject", "v1", aggregateId, institutionId, "actor", correlationId, causationId, mapOf("safe" to true))
        assertEquals(eventId, event.id()); assertEquals("type", event.type()); assertEquals("source", event.source()); assertEquals(now, event.time()); assertEquals("subject", event.subject()); assertEquals("v1", event.schemaVersion()); assertEquals(aggregateId, event.aggregateId()); assertEquals(institutionId, event.institutionId()); assertEquals("actor", event.actorId()); assertEquals(correlationId, event.correlationId()); assertEquals(causationId, event.causationId()); assertEquals(true, event.data()["safe"])
        assertThrows(UnsupportedOperationException::class.java) { (event.data as MutableMap)["unsafe"] = true }
    }

    @Test fun inboxOutboxAndDlqMetadataValidate() {
        val context = CorrelationContext(correlationId, "trace", institutionId, "actor")
        assertInvalid { InboxMetadata(null!!, "consumer", now) }; assertInvalid { InboxMetadata(eventId, "", now) }
        val inbox = InboxMetadata(eventId, "consumer", now); assertEquals(eventId, inbox.eventId()); assertEquals("consumer", inbox.consumer()); assertEquals(now, inbox.processedAt())
        assertInvalid { OutboxMetadata(null!!, "topic", 0, now, context) }; assertInvalid { OutboxMetadata(eventId, "", 0, now, context) }; assertInvalid { OutboxMetadata(eventId, "topic", -1, now, context) }
        val outbox = OutboxMetadata(eventId, "topic", 0, now, context); assertEquals(eventId, outbox.eventId()); assertEquals("topic", outbox.topic()); assertEquals(0, outbox.attempts()); assertEquals(now, outbox.availableAt()); assertEquals(context, outbox.correlation())
        assertInvalid { DlqMetadata(null!!, "topic", 0, 0, 1, now, "ERROR", context) }; assertInvalid { DlqMetadata(eventId, "", 0, 0, 1, now, "ERROR", context) }; assertInvalid { DlqMetadata(eventId, "topic", -1, 0, 1, now, "ERROR", context) }; assertInvalid { DlqMetadata(eventId, "topic", 0, -1, 1, now, "ERROR", context) }; assertInvalid { DlqMetadata(eventId, "topic", 0, 0, 0, now, "ERROR", context) }; assertInvalid { DlqMetadata(eventId, "topic", 0, 0, 1, now, "", context) }
        val dlq = DlqMetadata(eventId, "topic", 0, 0, 1, now, "ERROR", context); assertEquals(eventId, dlq.eventId()); assertEquals("topic", dlq.originalTopic()); assertEquals(0, dlq.partition()); assertEquals(0L, dlq.offset()); assertEquals(1, dlq.attempts()); assertEquals(now, dlq.failedAt()); assertEquals("ERROR", dlq.errorCode()); assertEquals(context, dlq.correlation())
    }

    private fun assertInvalid(action: () -> Unit) { assertThrows(RuntimeException::class.java, action) }
}
