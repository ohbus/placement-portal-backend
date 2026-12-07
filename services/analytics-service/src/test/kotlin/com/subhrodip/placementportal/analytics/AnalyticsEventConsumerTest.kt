package com.subhrodip.placementportal.analytics

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.json.JsonMapper
import io.micrometer.core.instrument.Metrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.util.UUID

internal class AnalyticsEventConsumerTest {
    @Test
    fun consumesDomainTopicsIntoTheProjectionService() {
        val store = RecordingStore()
        val consumer = AnalyticsEventConsumer(
            ObjectMapper(),
            AnalyticsProjectionService(store, Clock.systemUTC()),
        )
        val payload = """
            {"specversion":"1.0","id":"$EVENT_ID","type":"student.enrolled","time":"2026-01-01T00:00:00Z",
             "schemaVersion":"v1","institutionId":"$INSTITUTION","correlationId":"$CORRELATION_ID","data":{}}
        """.trimIndent()

        consumer.applicationSubmitted(payload)
        consumer.enrolled(payload)
        consumer.registration(payload)
        consumer.attendance(payload)
        consumer.payment(payload)
        consumer.resultPublished(payload)
        consumer.noticeDelivered(payload)

        assertEquals(1, store.applied)
        assertEquals("student.enrolled", store.last?.type)
    }

    @Test
    fun rejectsMalformedOrIncompleteCloudEvents() {
        val mapper = JsonMapper.builder().build()
        assertThrows(IllegalArgumentException::class.java) { AnalyticsEventConsumer.decode(mapper, "{}") }
        assertThrows(IllegalArgumentException::class.java) { AnalyticsEventConsumer.decode(mapper, "not-json") }
        assertThrows(IllegalArgumentException::class.java) {
            AnalyticsEventConsumer.decode(mapper, """{"specversion":"2.0","schemaVersion":"v1","data":{}}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AnalyticsEventConsumer.decode(mapper, """{"specversion":"1.0","schemaVersion":"v1"}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AnalyticsEventConsumer.decode(mapper, """{"specversion":"1.0","schemaVersion":"v1","data":"text"}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AnalyticsEventConsumer.decode(mapper, """{"specversion":"1.0","schemaVersion":"v1","id":123,"data":{}}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AnalyticsEventConsumer.decode(mapper, """{"specversion":"1.0","schemaVersion":"v1","id":"   ","data":{}}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            AnalyticsEventConsumer.decode(mapper, """{"specversion":"1.0","schemaVersion":"v1","id":"not-a-uuid","data":{}}""")
        }
    }

    @Test
    fun ignoresPoisonedPayloadsAndRecordsBoundedInvalidCounter() {
        val registry = SimpleMeterRegistry()
        Metrics.addRegistry(registry)
        try {
            val store = RecordingStore()
            val consumer = AnalyticsEventConsumer(
                ObjectMapper(),
                AnalyticsProjectionService(store, Clock.systemUTC()),
            )
            consumer.enrolled("not-json")
            consumer.enrolled(
                """
                {"specversion":"1.0","id":"$EVENT_ID","type":"student.enrolled","time":"2026-01-01T00:00:00Z",
                 "schemaVersion":"v1","institutionId":"$INSTITUTION","correlationId":"$CORRELATION_ID","data":{"email":"synthetic@example.test"}}
                """.trimIndent(),
            )
            assertEquals(0, store.applied)
            val counter = registry.find("analytics.events").tags("outcome", "INVALID").counter()
            assertEquals(2.0, counter?.count())
        } finally {
            Metrics.removeRegistry(registry)
            registry.close()
        }
    }

    private class RecordingStore : AnalyticsStore {
        private val values = mutableMapOf<String, KpiSnapshot>()
        var applied = 0
        var last: ProjectionEvent? = null

        override fun claim(event: ProjectionEvent): Boolean {
            if (last != null && last?.eventId == event.eventId) {
                return false
            }
            last = event
            return true
        }

        override fun apply(institutionId: UUID, kpiId: String, delta: BigDecimal, event: ProjectionEvent) {
            applied++
            values[kpiId] = KpiSnapshot(kpiId, institutionId, delta, event.occurredAt, "FRESH", event.eventId)
        }

        override fun read(institutionId: UUID, kpiId: String, now: Instant): KpiSnapshot =
            values[kpiId] ?: KpiSnapshot(kpiId, institutionId, BigDecimal.ZERO, null, "NEVER", null)

        override fun quarantine(event: ProjectionEvent, reason: String) {
        }
    }

    private companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101")
        private val EVENT_ID = UUID.fromString("00000000-0000-0000-0000-000000000201")
        private val CORRELATION_ID = UUID.fromString("00000000-0000-0000-0000-000000000301")
    }
}
