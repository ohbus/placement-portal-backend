package com.subhrodip.placementportal.assessment

import io.micrometer.core.instrument.Metrics
import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Singleton
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

/** Publishes assessment events only after their transaction commits. */
@Singleton
internal class AssessmentOutboxPublisher(
    private val dataSource: DataSource,
    private val producer: AssessmentEventProducer,
) {
    @Scheduled(fixedDelay = "\${placementportal.outbox.poll-interval:1s}")
    fun publishAvailable() {
        try {
            repeat(20) {
                val claimed = claimNext() ?: return
                try {
                    check(publish(claimed.eventType, claimed.aggregateId, claimed.payload) != null) {
                        "broker acknowledgement missing"
                    }
                    inTransaction { connection -> markPublished(connection, claimed.eventId) }
                    Metrics.counter("placementportal_assessment_outbox_total", "outcome", "published").increment()
                } catch (failure: RuntimeException) {
                    val deadLettered = claimed.attempts >= claimed.maxAttempts &&
                        deadLetter(claimed.aggregateId, claimed.payload)
                    inTransaction { connection ->
                        updateFailure(connection, claimed.eventId, claimed.attempts, failure, deadLettered)
                    }
                    Metrics.counter(
                        "placementportal_assessment_outbox_total",
                        "outcome",
                        if (deadLettered) "dlq" else "retry",
                    ).increment()
                }
            }
        } catch (_: SQLException) {
            Metrics.counter("placementportal_assessment_outbox_total", "outcome", "storage_failure").increment()
        }
    }

    private fun claimNext(): ClaimedEvent? = inTransaction { connection ->
        connection.prepareStatement(
            "select event_id, aggregate_id, event_type, payload::text, attempts, max_attempts " +
                "from assessment_outbox where published=false and retry_status in ('PENDING','RETRY_PENDING') " +
                "and available_at<=now() order by created_at limit 1 for update skip locked",
        ).use { query ->
            query.executeQuery().use { rows ->
                if (!rows.next()) return@inTransaction null
                val eventId = rows.getObject("event_id", UUID::class.java)
                val aggregateId = rows.getString("aggregate_id")
                val eventType = rows.getString("event_type")
                val payload = rows.getString("payload")
                val attempts = rows.getInt("attempts") + 1
                val maxAttempts = maxOf(1, rows.getInt("max_attempts"))
                connection.prepareStatement(
                    "update assessment_outbox set attempts=?, available_at=now()+interval '30 seconds' where event_id=?",
                ).use { update ->
                    update.setInt(1, attempts)
                    update.setObject(2, eventId)
                    update.executeUpdate()
                }
                ClaimedEvent(eventId, aggregateId, eventType, payload, attempts, maxAttempts)
            }
        }
    }

    private fun <T> inTransaction(block: (Connection) -> T): T {
        dataSource.connection.use { connection ->
            connection.autoCommit = false
            try {
                val result = block(connection)
                connection.commit()
                return result
            } catch (failure: SQLException) {
                try {
                    connection.rollback()
                } catch (_: SQLException) {
                }
                throw failure
            } catch (failure: RuntimeException) {
                try {
                    connection.rollback()
                } catch (_: SQLException) {
                }
                throw failure
            }
        }
    }

    private fun publish(eventType: String, aggregateId: String, payload: String) = when (eventType) {
        "assessment.result.published" -> producer.resultPublished(aggregateId, payload)
        "assessment.result.corrected" -> producer.resultCorrected(aggregateId, payload)
        "assessment.transcript.generated" -> producer.transcriptGenerated(aggregateId, payload)
        else -> throw IllegalArgumentException("unsupported assessment event: $eventType")
    }

    private fun markPublished(connection: Connection, eventId: UUID) {
        connection.prepareStatement("update assessment_outbox set published=true,retry_status='PUBLISHED' where event_id=?").use {
            it.setObject(1, eventId)
            it.executeUpdate()
        }
    }

    private fun deadLetter(aggregateId: String, payload: String): Boolean = try {
        producer.deadLetter(aggregateId, payload) != null
    } catch (_: RuntimeException) {
        false
    }

    private fun updateFailure(connection: Connection, eventId: UUID, attempts: Int, failure: RuntimeException, deadLettered: Boolean) {
        val status = if (deadLettered) "DLQ" else "RETRY_PENDING"
        val delay = minOf(60L, 1L shl minOf(6, attempts))
        connection.prepareStatement("update assessment_outbox set attempts=?,retry_status=?,available_at=now()+(? * interval '1 second'),last_error=? where event_id=?").use {
            it.setInt(1, attempts)
            it.setString(2, status)
            it.setLong(3, delay)
            it.setString(4, failure.javaClass.simpleName)
            it.setObject(5, eventId)
            it.executeUpdate()
        }
    }

    private data class ClaimedEvent(
        val eventId: UUID,
        val aggregateId: String,
        val eventType: String,
        val payload: String,
        val attempts: Int,
        val maxAttempts: Int,
    )
}
