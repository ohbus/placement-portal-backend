package com.subhrodip.placementportal.access

import org.apache.kafka.clients.producer.RecordMetadata
import org.apache.kafka.common.TopicPartition
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

internal class OutboxPublisherTest {
    @Test
    fun publishesEverySupportedTopicAndCommitsOnlyAcknowledgedRows() {
        val jdbc = AuditJdbcFixture()
        jdbc.queries.add(
            listOf(
                event("topology.institution.v1", 0, 3),
                event("topology.campus.v1", 0, 3),
                event("topology.department.v1", 0, 3),
                event("topology.relationship.v1", 0, 3),
                event("identity.membership.v1", 0, 3),
                event("identity.role.v1", 0, 3),
                event("identity.permission.v1", 0, 3)
            )
        )
        jdbc.queries.add(emptyList())
        val methods = ArrayList<String>()
        val producer = AuditJdbcFixture.proxy(PlatformEventProducer::class.java) { _, method, _ ->
            methods.add(method.name)
            acknowledgement()
        }
        OutboxPublisher(jdbc.dataSource(), producer).publishAvailable()
        assertEquals(
            listOf(
                "institutionCreated",
                "campusCreated",
                "departmentCreated",
                "relationshipCreated",
                "membershipChanged",
                "roleChanged",
                "permissionChanged"
            ),
            methods
        )
        assertEquals(7, jdbc.sql.count { it.contains("published_at = now()") })
        assertTrue(jdbc.committed)
    }

    @Test
    fun parksUnsupportedTopicsAndRecordsMalformedFailureWithoutRetry() {
        val jdbc = AuditJdbcFixture()
        jdbc.queries.add(listOf(event("unknown", 0, 3)))
        jdbc.queries.add(emptyList())
        val producer = AuditJdbcFixture.proxy(PlatformEventProducer::class.java) { _, _, _ -> acknowledgement() }
        OutboxPublisher(jdbc.dataSource(), producer).publishAvailable()
        val failure = jdbc.bindings[1]
        assertEquals("MALFORMED", failure[6])
        assertEquals(false, failure[7])
        assertEquals("DEAD_LETTER", failure[8])
        assertEquals("MISSING_CORRELATION_ID", jdbc.bindings[2][10])
        assertTrue(jdbc.committed)
    }

    @Test
    fun retriesMissingAcknowledgementsUntilExhaustion() {
        for (attempts in intArrayOf(0, 2)) {
            val jdbc = AuditJdbcFixture()
            val event = event("topology.campus.v1", attempts, 3)
            event["correlation_id"] = UUID.randomUUID()
            jdbc.queries.add(listOf(event))
            jdbc.queries.add(emptyList())
            val producer = AuditJdbcFixture.proxy(PlatformEventProducer::class.java) { _, _, _ -> null }
            OutboxPublisher(jdbc.dataSource(), producer).publishAvailable()
            val failure = jdbc.bindings[1]
            assertEquals(attempts + 1, failure[1])
            assertEquals(if (attempts == 0) "RETRYABLE" else "RETRY_EXHAUSTED", failure[6])
            assertEquals(attempts == 0, failure[7])
            assertEquals(if (attempts == 0) "RETRY_PENDING" else "DEAD_LETTER", failure[8])
            assertEquals(if (attempts == 0) 3 else 4, jdbc.sql.size)
            if (attempts > 0) assertEquals("NONE", jdbc.bindings[2][10])
        }
    }

    @Test
    fun publishesDeadLetterPayloadWithEscapedAndNullableContext() {
        val jdbc = AuditJdbcFixture()
        jdbc.queries.add(emptyList())
        val deadLetter = deadLetter(0)
        deadLetter["correlation_id"] = UUID.randomUUID()
        deadLetter["original_topic"] = "synthetic\\\"topic"
        jdbc.queries.add(listOf(deadLetter))
        val payloads = ArrayList<String>()
        val producer = AuditJdbcFixture.proxy(PlatformEventProducer::class.java) { _, _, args ->
            payloads.add(args[1] as String)
            acknowledgement()
        }
        OutboxPublisher(jdbc.dataSource(), producer).publishAvailable()
        assertTrue(payloads[0].contains("synthetic\\\\\\\"topic"))
        assertTrue(payloads[0].contains("\"traceparent\":null"))
        assertTrue(payloads[0].contains(deadLetter["correlation_id"].toString()))
        assertTrue(jdbc.sql[2].contains("dlq_status = 'PUBLISHED'"))
    }

    @Test
    fun boundsDeadLetterRetriesAndDoesNotCommitWhenDatabaseUnavailable() {
        for (attempts in intArrayOf(0, 4)) {
            val jdbc = AuditJdbcFixture()
            jdbc.queries.add(emptyList())
            jdbc.queries.add(listOf(deadLetter(attempts)))
            val producer = AuditJdbcFixture.proxy(PlatformEventProducer::class.java) { _, _, _ ->
                throw IllegalStateException("synthetic broker outage")
            }
            OutboxPublisher(jdbc.dataSource(), producer).publishAvailable()
            assertEquals(attempts + 1, jdbc.bindings[2][1])
            assertEquals(if (attempts == 0) "PENDING" else "FAILED", jdbc.bindings[2][3])
        }
        val jdbc = AuditJdbcFixture()
        jdbc.fail = true
        val producer = AuditJdbcFixture.proxy(PlatformEventProducer::class.java) { _, _, _ -> acknowledgement() }
        OutboxPublisher(jdbc.dataSource(), producer).publishAvailable()
        assertFalse(jdbc.committed)
    }

    companion object {
        private fun event(topic: String, attempts: Int, maxAttempts: Int): MutableMap<String, Any?> {
            val event = HashMap<String, Any?>()
            event["event_id"] = UUID.randomUUID()
            event["topic"] = topic
            event["event_key"] = "synthetic-key"
            event["payload"] = "{}"
            event["attempts"] = attempts
            event["max_attempts"] = maxAttempts
            return event
        }

        private fun deadLetter(attempts: Int): MutableMap<String, Any?> {
            val row = event("topology.campus.v1", 3, 5)
            row["original_topic"] = "topology.campus.v1"
            row["failed_at"] = Timestamp.from(Instant.parse("2026-01-01T00:00:00Z"))
            row["error_code"] = "SYNTHETIC"
            row["dlq_attempts"] = attempts
            return row
        }

        private fun acknowledgement(): RecordMetadata =
            RecordMetadata(TopicPartition("synthetic-topic", 0), 0, 0, 0L, 0, 0)
    }
}
