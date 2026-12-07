package com.subhrodip.placementportal.academics

import io.micrometer.core.instrument.Metrics
import io.micronaut.data.connection.annotation.Connectable
import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Singleton
import org.apache.kafka.clients.producer.RecordMetadata
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

@Singleton
open class AcademicOutboxPublisher(private val dataSource: DataSource, private val producer: AcademicEventProducer) {
    @Scheduled(fixedDelay = "\${placementportal.outbox.poll-interval:1s}")
    @Connectable
    open fun publishAvailable() {
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                connection.prepareStatement("select event_id, aggregate_id, payload::text, attempts, max_attempts from academic_outbox where published_at is null and retry_status in ('PENDING','RETRY_PENDING') and available_at <= now() order by created_at limit 20 for update skip locked").use { query ->
                    query.executeQuery().use { rows ->
                        while (rows.next()) {
                            val eventId = rows.getObject("event_id", UUID::class.java)
                            val aggregateId = rows.getObject("aggregate_id", UUID::class.java).toString()
                            val payload = rows.getString("payload")
                            val attempts = rows.getInt("attempts") + 1
                            val maxAttempts = maxOf(1, rows.getInt("max_attempts"))
                            try {
                                val acknowledgement = producer.publish(aggregateId, payload)
                                check(acknowledgement != null) { "broker acknowledgement missing" }
                                updatePublished(connection, eventId)
                                Metrics.counter("placementportal_academics_outbox_total", "outcome", "published").increment()
                            } catch (failure: RuntimeException) {
                                var deadLettered = false
                                if (attempts >= maxAttempts) {
                                    try { deadLettered = producer.deadLetter(aggregateId, payload) != null } catch (_: RuntimeException) { }
                                }
                                updateFailure(connection, eventId, attempts, maxAttempts, failure.javaClass.simpleName, deadLettered)
                                Metrics.counter("placementportal_academics_outbox_total", "outcome", if (deadLettered) "dlq" else "retry").increment()
                            }
                        }
                    }
                }
                connection.commit()
            }
        } catch (_: SQLException) { Metrics.counter("placementportal_academics_outbox_total", "outcome", "storage_failure").increment() }
    }

    private fun updatePublished(connection: Connection, eventId: UUID) {
        connection.prepareStatement("update academic_outbox set published_at=now(), retry_status='PUBLISHED' where event_id=?").use { update -> update.setObject(1, eventId); update.executeUpdate() }
    }

    private fun updateFailure(connection: Connection, eventId: UUID, attempts: Int, maxAttempts: Int, error: String, deadLettered: Boolean) {
        val status = if (deadLettered) "DLQ" else "RETRY_PENDING"
        connection.prepareStatement("update academic_outbox set attempts=?, retry_status=?, available_at=now()+(? * interval '1 second'), last_error=? where event_id=?").use { update ->
            update.setInt(1, attempts); update.setString(2, status); update.setLong(3, minOf(60L, 1L shl minOf(6, attempts))); update.setString(4, error.take(500)); update.setObject(5, eventId); update.executeUpdate()
        }
    }
}
