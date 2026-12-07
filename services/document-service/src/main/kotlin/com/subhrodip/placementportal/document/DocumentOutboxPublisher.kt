package com.subhrodip.placementportal.document

import io.micrometer.core.instrument.Metrics
import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Singleton
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

@Singleton
internal class DocumentOutboxPublisher(private val dataSource: DataSource, private val producer: DocumentEventProducer) {
    @Scheduled(fixedDelay = "${'$'}{placementportal.outbox.poll-interval:1s}")
    fun publishAvailable() {
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                connection.prepareStatement("select event_id, document_id, payload::text from document_outbox where published_at is null order by created_at limit 20 for update skip locked").use { query ->
                    query.executeQuery().use { rows ->
                        while (rows.next()) {
                            val eventId = rows.getObject("event_id", UUID::class.java); val documentId = rows.getObject("document_id", UUID::class.java); val payload = rows.getString("payload")
                            try { producer.publish(documentId.toString(), payload) ?: error("broker acknowledgement missing"); markPublished(connection, eventId); Metrics.counter("placementportal_document_outbox_total", "outcome", "published").increment() }
                            catch (_: RuntimeException) { Metrics.counter("placementportal_document_outbox_total", "outcome", "retry").increment() }
                        }
                    }
                }
                connection.commit()
            }
        } catch (_: SQLException) { Metrics.counter("placementportal_document_outbox_total", "outcome", "storage_failure").increment() }
    }
    private fun markPublished(connection: Connection, eventId: UUID) { connection.prepareStatement("update document_outbox set published_at=now() where event_id=?").use { update -> update.setObject(1, eventId); update.executeUpdate() } }
}
