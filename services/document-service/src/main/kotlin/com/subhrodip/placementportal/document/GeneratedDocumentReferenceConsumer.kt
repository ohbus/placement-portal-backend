package com.subhrodip.placementportal.document

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.configuration.kafka.annotation.Topic
import io.micronaut.context.annotation.Context
import jakarta.inject.Singleton
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

@Singleton
@Context
class GeneratedDocumentReferenceConsumer(private val dataSource: DataSource?, private val objectMapper: ObjectMapper) {
    @Topic("assessment.transcript.generated.v1")
    fun consume(payload: String) {
        try {
            val root = objectMapper.readTree(payload)
            require(root, "specversion", "1.0"); require(root, "schemaVersion", "v1")
            val eventId = uuid(root, "id"); val institutionId = uuid(root, "institutionId"); val correlationId = uuid(root, "correlationId")
            val data = root.path("data"); val studentId = uuid(data, "studentId"); val resultVersionId = uuid(data, "resultVersionId")
            val transcriptId = uuid(root, "aggregateId"); val reference = text(data, "documentReference")
            val traceparent = root.path("traceparent").takeIf { it.isTextual }?.textValue()
            require(reference.startsWith("private://transcripts/")) { "transcript reference must remain private" }
            project(eventId, institutionId, studentId, resultVersionId, transcriptId, reference, correlationId, traceparent)
        } catch (invalid: IllegalArgumentException) { throw invalid } catch (failure: Exception) {
            throw IllegalArgumentException("transcript event is malformed", failure)
        }
    }

    private fun project(eventId: UUID, institutionId: UUID, studentId: UUID, resultVersionId: UUID, transcriptId: UUID, reference: String, correlationId: UUID, traceparent: String?) {
        try {
            dataSource!!.connection.use { connection: Connection ->
                connection.autoCommit = false
                connection.prepareStatement("insert into generated_document_references(event_id,institution_id,transcript_id,student_id,result_version_id,source_reference,correlation_id,traceparent,created_at) values (?,?,?,?,?,?,?, ?,now()) on conflict (event_id) do nothing").use { statement: PreparedStatement ->
                    statement.setObject(1, eventId); statement.setObject(2, institutionId); statement.setObject(3, transcriptId); statement.setObject(4, studentId); statement.setObject(5, resultVersionId); statement.setString(6, reference); statement.setObject(7, correlationId); statement.setString(8, traceparent); statement.executeUpdate()
                }
                connection.commit()
            }
        } catch (_: SQLException) { throw DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE) }
    }

    private fun require(root: JsonNode, field: String, expected: String) { require(expected == text(root, field)) { "unsupported event envelope" } }
    private fun uuid(root: JsonNode, field: String): UUID = try { UUID.fromString(text(root, field)) } catch (invalid: IllegalArgumentException) { throw IllegalArgumentException("invalid transcript event UUID", invalid) }
    private fun text(root: JsonNode, field: String): String = root.get(field)?.takeIf { it.isTextual && !it.textValue().isNullOrBlank() }?.textValue() ?: throw IllegalArgumentException("transcript event field is required: $field")
}
