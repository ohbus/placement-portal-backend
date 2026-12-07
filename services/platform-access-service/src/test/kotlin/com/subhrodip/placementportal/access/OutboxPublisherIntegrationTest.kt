package com.subhrodip.placementportal.access

import org.apache.kafka.clients.producer.RecordMetadata
import org.apache.kafka.common.TopicPartition
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.containers.PostgreSQLContainer
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal class OutboxPublisherIntegrationTest {
    @Test
    fun requiresBrokerAcknowledgementBeforeMarkingPublished() {
        startPostgres().use { postgres ->
            val dataSource = migrate(postgres)
            val eventId = UUID.randomUUID()
            val publishCalls = AtomicInteger()
            val producer = producer { _, method, _ ->
                if (method.name == "campusCreated") {
                    publishCalls.incrementAndGet()
                    null
                } else {
                    acknowledgement("platform.events.v1.dlq")
                }
            }
            insertOutbox(dataSource, eventId, "topology.campus.v1", 3, "{}", CORRELATION_ID, TRACEPARENT)

            OutboxPublisher(dataSource, producer).publishAvailable()

            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "select published_at, attempts, retry_status from outbox_events where event_id = '$eventId'"
                    ).use { result ->
                        assertTrue(result.next())
                        assertNull(result.getTimestamp("published_at"))
                        assertEquals(1, result.getInt("attempts"))
                        assertEquals("RETRY_PENDING", result.getString("retry_status"))
                    }
                }
            }
            assertEquals(1, publishCalls.get())
        }
    }

    @Test
    fun stopsAfterBoundedRetryLimit() {
        startPostgres().use { postgres ->
            val dataSource = migrate(postgres)
            val eventId = UUID.randomUUID()
            val publishCalls = AtomicInteger()
            val producer = producer { _, method, _ ->
                if (method.name == "campusCreated") {
                    publishCalls.incrementAndGet()
                    throw RuntimeException("synthetic broker outage")
                }
                acknowledgement("platform.events.v1.dlq")
            }
            insertOutbox(dataSource, eventId, "topology.campus.v1", 2, "{}", CORRELATION_ID, TRACEPARENT)
            val publisher = OutboxPublisher(dataSource, producer)

            publisher.publishAvailable()
            makeAvailable(dataSource, eventId)
            publisher.publishAvailable()
            makeAvailable(dataSource, eventId)
            publisher.publishAvailable()

            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "select attempts, retryable, retry_status, published_at " +
                            "from outbox_events where event_id = '$eventId'"
                    ).use { result ->
                        assertTrue(result.next())
                        assertEquals(2, result.getInt("attempts"))
                        assertFalse(result.getBoolean("retryable"))
                        assertEquals("DEAD_LETTER", result.getString("retry_status"))
                        assertNull(result.getTimestamp("published_at"))
                    }
                }
            }
            assertEquals(2, publishCalls.get())
        }
    }

    @Test
    fun publishesDlqAfterExhaustionAndPreservesOriginalRowAndContext() {
        startPostgres().use { postgres ->
            val dataSource = migrate(postgres)
            val eventId = UUID.randomUUID()
            val dlqPayload = AtomicReference<String>()
            val producer = producer { _, method, arguments ->
                if (method.name == "campusCreated") {
                    throw RuntimeException("synthetic broker outage")
                }
                if (method.name == "deadLetter") {
                    dlqPayload.set(arguments[1] as String)
                    acknowledgement("platform.events.v1.dlq")
                } else {
                    acknowledgement("platform.events.v1.dlq")
                }
            }
            insertOutbox(dataSource, eventId, "topology.campus.v1", 1, "{\"value\":\"original\"}", CORRELATION_ID, TRACEPARENT)

            OutboxPublisher(dataSource, producer).publishAvailable()

            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "select o.topic, o.event_key, o.payload::text, " +
                            "o.correlation_id, o.traceparent, d.original_topic, d.payload::text as dlq_payload, " +
                            "d.max_attempts, d.dlq_status from outbox_events o " +
                            "join outbox_dead_letters d on d.event_id = o.event_id where o.event_id = '$eventId'"
                    ).use { result ->
                        assertTrue(result.next())
                        assertEquals("topology.campus.v1", result.getString("topic"))
                        assertEquals(eventId.toString(), result.getString("event_key"))
                        assertEquals("{\"value\":\"original\"}", result.getString("payload").replace(" ", ""))
                        assertEquals(CORRELATION_ID, result.getObject("correlation_id", UUID::class.java))
                        assertEquals(TRACEPARENT, result.getString("traceparent"))
                        assertEquals("topology.campus.v1", result.getString("original_topic"))
                        assertEquals("{\"value\":\"original\"}", result.getString("dlq_payload").replace(" ", ""))
                        assertEquals(1, result.getInt("max_attempts"))
                        assertEquals("PUBLISHED", result.getString("dlq_status"))
                    }
                }
            }
            assertNotNull(dlqPayload.get())
            assertTrue(dlqPayload.get().contains(CORRELATION_ID.toString()))
            assertTrue(dlqPayload.get().contains(TRACEPARENT))
            assertTrue(dlqPayload.get().contains("original"))
        }
    }

    @Test
    fun quarantinesTerminalDlqWhenCorrelationIsMissing() {
        startPostgres().use { postgres ->
            val dataSource = migrate(postgres)
            val eventId = UUID.randomUUID()
            val dlqPayload = AtomicReference<String>()
            val producer = producer { _, method, arguments ->
                if (method.name == "campusCreated") {
                    throw RuntimeException("synthetic broker outage")
                }
                if (method.name == "deadLetter") {
                    dlqPayload.set(arguments[1] as String)
                }
                acknowledgement("platform.events.v1.dlq")
            }
            insertOutbox(dataSource, eventId, "topology.campus.v1", 1, "{\"value\":\"quarantine\"}", null, TRACEPARENT)

            OutboxPublisher(dataSource, producer).publishAvailable()

            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "select correlation_id, quarantine_reason, dlq_status " +
                            "from outbox_dead_letters where event_id = '$eventId'"
                    ).use { result ->
                        assertTrue(result.next())
                        assertNull(result.getObject("correlation_id"))
                        assertEquals("MISSING_CORRELATION_ID", result.getString("quarantine_reason"))
                        assertEquals("PUBLISHED", result.getString("dlq_status"))
                    }
                }
            }
            assertNotNull(dlqPayload.get())
            assertTrue(dlqPayload.get().contains("\"correlationId\":null"))
            assertTrue(dlqPayload.get().contains("MISSING_CORRELATION_ID"))
        }
    }

    companion object {
        private val CORRELATION_ID = UUID.fromString("00000000-0000-0000-0000-000000000010")
        private const val TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"

        private fun startPostgres(): PostgreSQLContainer<*> {
            assumeTrue(
                "true".equals(
                    System.getProperty("TESTCONTAINERS_ENABLED", System.getenv("TESTCONTAINERS_ENABLED")),
                    ignoreCase = true
                ),
                "set TESTCONTAINERS_ENABLED=true to run Docker-backed integration coverage"
            )
            val postgres = PostgreSQLContainer("postgres:16-alpine")
            postgres.start()
            return postgres
        }

        private fun migrate(postgres: PostgreSQLContainer<*>): PGSimpleDataSource {
            Flyway.configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .load()
                .migrate()
            val dataSource = PGSimpleDataSource()
            dataSource.setURL(postgres.jdbcUrl)
            dataSource.user = postgres.username
            dataSource.password = postgres.password
            return dataSource
        }

        private fun insertOutbox(
            dataSource: PGSimpleDataSource,
            eventId: UUID,
            topic: String,
            maxAttempts: Int,
            payload: String,
            correlationId: UUID?,
            traceparent: String?
        ) {
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "insert into outbox_events(event_id, topic, event_key, " +
                        "payload, attempts, available_at, correlation_id, traceparent, retryable, max_attempts, " +
                        "retry_status) values (?, ?, ?, cast(? as jsonb), 0, now(), ?, ?, true, ?, 'PENDING')"
                ).use { statement ->
                    statement.setObject(1, eventId)
                    statement.setString(2, topic)
                    statement.setString(3, eventId.toString())
                    statement.setString(4, payload)
                    statement.setObject(5, correlationId)
                    statement.setString(6, traceparent)
                    statement.setInt(7, maxAttempts)
                    statement.executeUpdate()
                }
            }
        }

        private fun makeAvailable(dataSource: PGSimpleDataSource, eventId: UUID) {
            dataSource.connection.use { connection ->
                connection.prepareStatement("update outbox_events set available_at = now() where event_id = ?")
                    .use { statement ->
                        statement.setObject(1, eventId)
                        statement.executeUpdate()
                    }
            }
        }

        private fun producer(handler: InvocationHandler): PlatformEventProducer {
            return Proxy.newProxyInstance(
                OutboxPublisherIntegrationTest::class.java.classLoader,
                arrayOf(PlatformEventProducer::class.java),
                handler
            ) as PlatformEventProducer
        }

        private fun acknowledgement(topic: String): RecordMetadata =
            RecordMetadata(TopicPartition(topic, 0), 0, 0, 0L, 0, 0)
    }
}
