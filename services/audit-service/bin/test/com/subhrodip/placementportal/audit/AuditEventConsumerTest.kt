package com.subhrodip.placementportal.audit

import com.fasterxml.jackson.databind.ObjectMapper
import org.apache.kafka.clients.producer.RecordMetadata
import org.apache.kafka.common.TopicPartition
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.UUID
import javax.sql.DataSource

internal class AuditEventConsumerTest {
    @Test
    fun decodesVersionedAuditCloudEvent() {
        val event = UUID.randomUUID()
        val institution = UUID.randomUUID()
        val aggregate = UUID.randomUUID()
        val correlation = UUID.randomUUID()
        val payload = """{"specversion":"1.0","schemaVersion":"v1","id":"$event","institutionId":"$institution","aggregateId":"$aggregate","correlationId":"$correlation","actorId":"actor","time":"2026-01-01T00:00:00Z","data":{"action":"REGISTER","outcome":"SUCCESS","retentionClass":"standard","reason":"test"}}"""
        val decoded = AuditEventConsumer.decode(ObjectMapper(), payload)
        assertEquals(event, decoded.eventId)
        assertEquals("REGISTER", decoded.action)
        assertEquals(institution, decoded.institutionId)
    }

    @Test
    fun rejectsMalformedOrUnversionedAuditEvents() {
        assertThrows(IllegalArgumentException::class.java) { AuditEventConsumer.decode(ObjectMapper(), "{}") }
        assertThrows(IllegalArgumentException::class.java) {
            AuditEventConsumer.decode(ObjectMapper(), """{"specversion":"1.0","schemaVersion":"v2"}""")
        }
    }

    @Test
    fun consumesValidEventWithoutDeadLettering() {
        val eventId = UUID.randomUUID()
        val payload = validPayload(eventId)
        val ingested = mutableListOf<AuditIngestionService.AuditEvent?>()
        val deadLettered = mutableListOf<Pair<String, String>>()
        val consumer = consumer(deadLettered) { event ->
            ingested.add(event)
            AuditIngestionService.IngestResult(AuditIngestionService.IngestStatus.ACCEPTED, eventId)
        }

        consumer.consume(payload)

        assertEquals(1, ingested.size)
        assertEquals(eventId, ingested[0]?.eventId)
        assertTrue(deadLettered.isEmpty())
    }

    @Test
    fun routesConflictExceptionToDeadLetter() {
        val eventId = UUID.randomUUID()
        val payload = validPayload(eventId)
        val deadLettered = mutableListOf<Pair<String, String>>()
        val consumer = consumer(deadLettered) {
            throw AuditIngestionService.ConflictException("conflict")
        }

        consumer.consume(payload)

        assertEquals(listOf(eventId.toString() to payload), deadLettered)
    }

    @Test
    fun routesIllegalArgumentExceptionToDeadLetter() {
        val deadLettered = mutableListOf<Pair<String, String>>()
        val consumer = consumer(deadLettered) {
            throw IllegalArgumentException("should not reach ingestion on malformed payload")
        }

        consumer.consume("{}")

        assertEquals(listOf("invalid-event" to "{}"), deadLettered)
    }

    @Test
    fun propagatesAuditIngestionExceptionWithoutDeadLettering() {
        val eventId = UUID.randomUUID()
        val payload = validPayload(eventId)
        val deadLettered = mutableListOf<Pair<String, String>>()
        val consumer = consumer(deadLettered) {
            throw AuditIngestionService.AuditIngestionException("storage unavailable")
        }

        assertThrows(AuditIngestionService.AuditIngestionException::class.java) {
            consumer.consume(payload)
        }
        assertTrue(deadLettered.isEmpty())
    }

    private fun validPayload(eventId: UUID): String {
        val institution = UUID.randomUUID()
        val aggregate = UUID.randomUUID()
        val correlation = UUID.randomUUID()
        return """{"specversion":"1.0","schemaVersion":"v1","id":"$eventId","institutionId":"$institution","aggregateId":"$aggregate","correlationId":"$correlation","actorId":"actor","time":"2026-01-01T00:00:00Z","data":{"action":"REGISTER","outcome":"SUCCESS","retentionClass":"standard","reason":"test"}}"""
    }

    private fun consumer(
        deadLettered: MutableList<Pair<String, String>>,
        onIngest: (AuditIngestionService.AuditEvent?) -> AuditIngestionService.IngestResult,
    ): AuditEventConsumer {
        val unusedDataSource = Proxy.newProxyInstance(
            DataSource::class.java.classLoader,
            arrayOf(DataSource::class.java),
        ) { _, _, _ -> throw UnsupportedOperationException("unused in unit test") } as DataSource
        val ingestion = object : AuditIngestionService(unusedDataSource) {
            override fun ingest(event: AuditEvent?): IngestResult = onIngest(event)
        }
        val deadLetter = object : AuditEventDeadLetterProducer {
            override fun deadLetter(eventId: String, payload: String): RecordMetadata {
                deadLettered.add(eventId to payload)
                return RecordMetadata(TopicPartition("audit.events.v1.dlq", 0), 0L, 0, 0L, 0, 0)
            }
        }
        return AuditEventConsumer(ObjectMapper(), ingestion, deadLetter)
    }
}
