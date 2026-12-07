package com.subhrodip.placementportal.access

import com.fasterxml.jackson.databind.ObjectMapper
import com.subhrodip.placementportal.errors.ErrorCatalog
import com.subhrodip.placementportal.errors.ErrorDefinition
import com.subhrodip.placementportal.errors.GovernedException
import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Inject
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import org.apache.kafka.clients.producer.RecordMetadata
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import java.util.LinkedHashMap
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import javax.sql.DataSource

@Singleton
open class OutboxPublisher @Inject constructor(
    private val dataSource: DataSource,
    private val producer: PlatformEventProducer,
    private val objectMapper: ObjectMapper
) {
    constructor(dataSource: DataSource, producer: PlatformEventProducer) : this(dataSource, producer, ObjectMapper())
    @Scheduled(fixedDelay = "\${placementportal.outbox.poll-interval:1s}")
    @Transactional
    internal open fun publishAvailable() {
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                connection.prepareStatement(
                    "select event_id, topic, event_key, payload::text, attempts, max_attempts, correlation_id, traceparent " +
                        "from outbox_events " +
                        "where published_at is null and retryable and retry_status in ('PENDING', 'RETRY_PENDING') " +
                        "and available_at <= now() " +
                        "order by available_at limit 20 for update skip locked"
                ).use { statement ->
                    statement.executeQuery().use { resultSet ->
                        while (resultSet.next()) {
                            val eventId = resultSet.getObject("event_id", UUID::class.java)
                            val topic = resultSet.getString("topic")
                            val key = resultSet.getString("event_key")
                            val payload = resultSet.getString("payload")
                            val attempts = resultSet.getInt("attempts")
                            val maxAttempts = resultSet.getInt("max_attempts")
                            val correlationId = resultSet.getObject("correlation_id", UUID::class.java)
                            val traceparent = resultSet.getString("traceparent")
                            try {
                                publish(topic, key, payload)
                                markPublished(connection, eventId)
                            } catch (e: GovernedException) {
                                LOG.warn(
                                    "outbox publish parked errorName={} eventId={}",
                                    e.definition().errorName(),
                                    eventId
                                )
                                if (markFailed(connection, eventId, attempts, maxAttempts, e.definition(), "MALFORMED")) {
                                    persistDeadLetter(
                                        connection, eventId, topic, key, payload, attempts + 1,
                                        maxAttempts, e.definition(), correlationId, traceparent
                                    )
                                }
                            } catch (_: RuntimeException) {
                                LOG.warn(
                                    "outbox publish failed errorName={} eventId={}",
                                    ErrorCatalog.OUTBOX_PUBLISH_FAILED.errorName(),
                                    eventId
                                )
                                if (markFailed(
                                        connection,
                                        eventId,
                                        attempts,
                                        maxAttempts,
                                        ErrorCatalog.OUTBOX_PUBLISH_FAILED,
                                        "RETRYABLE"
                                    )
                                ) {
                                    persistDeadLetter(
                                        connection, eventId, topic, key, payload, attempts + 1,
                                        maxAttempts, ErrorCatalog.RETRY_EXHAUSTED, correlationId, traceparent
                                    )
                                }
                            }
                        }
                    }
                }
                publishPendingDeadLetters(connection)
                connection.commit()
            }
        } catch (_: SQLException) {
            LOG.error(
                "outbox poll failed errorName={} code={}",
                ErrorCatalog.DATABASE_UNAVAILABLE.errorName(),
                ErrorCatalog.DATABASE_UNAVAILABLE.code()
            )
        }
    }

    private fun publish(topic: String, key: String, payload: String): RecordMetadata {
        val acknowledgement = when (topic) {
            "topology.institution.v1" -> producer.institutionCreated(key, payload)
            "identity.membership.v1" -> producer.membershipChanged(key, payload)
            "identity.role.v1" -> producer.roleChanged(key, payload)
            "identity.permission.v1" -> producer.permissionChanged(key, payload)
            "topology.campus.v1" -> producer.campusCreated(key, payload)
            "topology.department.v1" -> producer.departmentCreated(key, payload)
            "topology.relationship.v1" -> producer.relationshipCreated(key, payload)
            else -> throw GovernedException(ErrorCatalog.EVENT_CORRUPT)
        }
        return requireAcknowledgement(acknowledgement)
    }

    private fun publishPendingDeadLetters(connection: Connection) {
        connection.prepareStatement(
            """
            select event_id, original_topic, event_key, payload::text, partition, offset_value, attempts,
                failed_at, error_code, correlation_id, traceparent, quarantine_reason, dlq_attempts
            from outbox_dead_letters
            where dlq_published_at is null and dlq_status = 'PENDING' and dlq_available_at <= now()
                and dlq_attempts < max_attempts
            order by failed_at
            limit 20
            for update skip locked
            """.trimIndent()
        ).use { statement ->
            statement.executeQuery().use { resultSet ->
                while (resultSet.next()) {
                    val eventId = resultSet.getObject("event_id", UUID::class.java)
                    try {
                        requireAcknowledgement(
                            producer.deadLetter(
                                resultSet.getString("event_key"),
                                deadLetterPayload(resultSet)
                            )
                        )
                        markDeadLetterPublished(connection, eventId)
                    } catch (_: RuntimeException) {
                        markDeadLetterFailed(connection, eventId, resultSet.getInt("dlq_attempts"))
                    }
                }
            }
        }
    }

    private fun deadLetterPayload(resultSet: ResultSet): String {
        val envelope = LinkedHashMap<String, Any?>()
        envelope["eventId"] = resultSet.getObject("event_id", UUID::class.java).toString()
        envelope["originalTopic"] = resultSet.getString("original_topic")
        envelope["partition"] = resultSet.getInt("partition")
        envelope["offset"] = resultSet.getLong("offset_value")
        envelope["attempts"] = resultSet.getInt("attempts")
        envelope["failedAt"] = resultSet.getTimestamp("failed_at").toInstant().toString()
        envelope["errorCode"] = resultSet.getString("error_code")
        envelope["correlationId"] = resultSet.getString("correlation_id")
        envelope["traceparent"] = resultSet.getString("traceparent")
        envelope["quarantineReason"] = resultSet.getString("quarantine_reason")
        envelope["payload"] = objectMapper.readTree(resultSet.getString("payload") ?: "null")
        return objectMapper.writeValueAsString(envelope)
    }

    companion object {
        private val LOG = LoggerFactory.getLogger(OutboxPublisher::class.java)

        private fun requireAcknowledgement(acknowledgement: RecordMetadata?): RecordMetadata {
            return acknowledgement ?: throw IllegalStateException("broker acknowledgement missing")
        }

        private fun markPublished(connection: Connection, eventId: UUID) {
            connection.prepareStatement(
                "update outbox_events set published_at = now(), retry_status = 'PUBLISHED', retryable = true " +
                    "where event_id = ?"
            ).use { statement ->
                statement.setObject(1, eventId)
                statement.executeUpdate()
            }
        }

        private fun markFailed(
            connection: Connection,
            eventId: UUID,
            attempts: Int,
            maxAttempts: Int,
            failure: ErrorDefinition,
            failureClass: String
        ): Boolean {
            val nextAttempt = attempts + 1
            val retryable = failureClass == "RETRYABLE" && nextAttempt < maxOf(1, maxAttempts)
            val deadLettered = !retryable
            val reported = if (retryable) {
                failure
            } else if (failureClass == "RETRYABLE") {
                ErrorCatalog.RETRY_EXHAUSTED
            } else {
                failure
            }
            val reportedClass = if (retryable) {
                failureClass
            } else if (failureClass == "RETRYABLE") {
                "RETRY_EXHAUSTED"
            } else {
                failureClass
            }
            connection.prepareStatement(
                "update outbox_events set attempts = ?, available_at = now() + (? * interval '1 second'), " +
                    "last_error = ?, error_code = ?, error_name = ?, failure_class = ?, retryable = ?, " +
                    "retry_status = ?, failed_at = now(), " +
                    "dead_lettered_at = case when ? then now() else dead_lettered_at end where event_id = ?"
            ).use { statement ->
                statement.setInt(1, nextAttempt)
                val backoffSeconds = minOf(60L, 1L shl minOf(6, nextAttempt))
                statement.setLong(2, backoffSeconds + ThreadLocalRandom.current().nextLong(2))
                statement.setString(3, reported.safeDetail())
                statement.setString(4, reported.code())
                statement.setString(5, reported.errorName())
                statement.setString(6, reportedClass)
                statement.setBoolean(7, retryable)
                statement.setString(8, if (deadLettered) "DEAD_LETTER" else "RETRY_PENDING")
                statement.setBoolean(9, deadLettered)
                statement.setObject(10, eventId)
                statement.executeUpdate()
            }
            return deadLettered
        }

        private fun persistDeadLetter(
            connection: Connection,
            eventId: UUID,
            topic: String,
            key: String,
            payload: String,
            attempts: Int,
            maxAttempts: Int,
            failure: ErrorDefinition,
            correlationId: UUID?,
            traceparent: String?
        ) {
            connection.prepareStatement(
                """
                insert into outbox_dead_letters(event_id, original_topic, event_key, payload, partition, offset_value,
                    attempts, max_attempts, failed_at, error_code, correlation_id, traceparent, quarantine_reason)
                values (?, ?, ?, cast(? as jsonb), 0, 0, ?, ?, now(), ?, ?, ?, ?)
                on conflict (event_id) do nothing
                """.trimIndent()
            ).use { statement ->
                statement.setObject(1, eventId)
                statement.setString(2, topic)
                statement.setString(3, key)
                statement.setString(4, payload)
                statement.setInt(5, attempts)
                statement.setInt(6, maxAttempts)
                statement.setString(7, failure.code())
                statement.setObject(8, correlationId)
                statement.setString(9, traceparent)
                statement.setString(10, if (correlationId == null) "MISSING_CORRELATION_ID" else "NONE")
                statement.executeUpdate()
            }
        }

        private fun markDeadLetterPublished(connection: Connection, eventId: UUID) {
            connection.prepareStatement(
                "update outbox_dead_letters set dlq_published_at = now(), dlq_status = 'PUBLISHED' where event_id = ?"
            ).use { statement ->
                statement.setObject(1, eventId)
                statement.executeUpdate()
            }
        }

        private fun markDeadLetterFailed(connection: Connection, eventId: UUID, attempts: Int) {
            val nextAttempt = attempts + 1
            val abandoned = nextAttempt >= 5
            connection.prepareStatement(
                """
                update outbox_dead_letters
                set dlq_attempts = ?, dlq_available_at = now() + (? * interval '1 second'),
                    dlq_status = ?, dlq_last_error = ?
                where event_id = ?
                """.trimIndent()
            ).use { statement ->
                statement.setInt(1, nextAttempt)
                statement.setLong(2, minOf(60L, 1L shl minOf(6, nextAttempt)))
                statement.setString(3, if (abandoned) "FAILED" else "PENDING")
                statement.setString(4, ErrorCatalog.OUTBOX_PUBLISH_FAILED.errorName())
                statement.setObject(5, eventId)
                statement.executeUpdate()
            }
        }
    }
}
