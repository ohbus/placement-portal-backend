package com.subhrodip.placementportal.admissions

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.configuration.kafka.annotation.KafkaListener
import io.micronaut.configuration.kafka.annotation.OffsetReset
import io.micronaut.configuration.kafka.annotation.Topic
import jakarta.inject.Singleton
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

/** Projects privacy-safe document scan events into the admissions-owned reference table. */
@Singleton
@KafkaListener(groupId = "admissions-document-references", offsetReset = OffsetReset.EARLIEST)
class DocumentReferenceProjection(private val dataSource: DataSource, private val objectMapper: ObjectMapper) {
    @Topic(TOPIC)
    fun consume(payload: String) {
        try {
            val event = objectMapper.readTree(payload)
            require(required(event, "specversion") == "1.0" && required(event, "schemaVersion") == "v1" && required(event, "type") == "document.scan.completed")
            val data = event.path("data")
            val eventId = UUID.fromString(required(event, "id"))
            val documentId = UUID.fromString(required(data, "documentId"))
            val institutionId = UUID.fromString(required(data, "institutionId"))
            val scanStatus = when (required(data, "scanStatus")) {
                "AVAILABLE" -> "CLEAN"
                "QUARANTINED" -> "QUARANTINED"
                else -> error("unsupported scan status")
            }
            val ownerHash = required(data, "ownerHash")
            require(ownerHash.matches(Regex("[a-f0-9]{64}")))
            val expiresAt = Instant.parse(required(data, "expiresAt"))
            require(expiresAt.isAfter(Instant.now()))
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    connection.prepareStatement("insert into document_reference_events(event_id, document_id, institution_id, received_at) values (?, ?, ?, now()) on conflict (event_id) do nothing").use { receipt ->
                        receipt.setObject(1, eventId); receipt.setObject(2, documentId); receipt.setObject(3, institutionId)
                        if (receipt.executeUpdate() == 0) { connection.rollback(); return }
                    }
                    connection.prepareStatement("insert into document_references(document_id, institution_id, applicant_reference, applicant_reference_hash, scan_status, expires_at) values (?, ?, 'event-projection', ?, ?, ?) on conflict (document_id) do update set institution_id=excluded.institution_id, applicant_reference_hash=excluded.applicant_reference_hash, scan_status=excluded.scan_status, expires_at=excluded.expires_at").use { statement ->
                        statement.setObject(1, documentId); statement.setObject(2, institutionId); statement.setString(3, ownerHash); statement.setString(4, scanStatus); statement.setTimestamp(5, Timestamp.from(expiresAt)); statement.executeUpdate()
                    }
                    connection.commit()
                } catch (failure: Exception) {
                    try {
                        connection.rollback()
                    } catch (rollbackFailure: Exception) {
                        failure.addSuppressed(rollbackFailure)
                    }
                    throw failure
                }
            }
        } catch (failure: Exception) {
            throw IllegalArgumentException("document event projection failed", failure)
        }
    }

    private fun required(node: JsonNode, field: String): String = node.get(field)?.takeIf { it.isTextual && !it.textValue().isNullOrBlank() }?.textValue()
        ?: error("document event field is required: $field")

    companion object { private const val TOPIC = "documents.events.v1" }
}
