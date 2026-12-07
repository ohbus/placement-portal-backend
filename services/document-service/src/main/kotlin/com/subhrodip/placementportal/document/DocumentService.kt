package com.subhrodip.placementportal.document

import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID
import javax.sql.DataSource

@Singleton
class DocumentService(private val dataSource: DataSource, private val objectStore: ObjectStore, private val virusScanner: VirusScanner) {
    fun upload(authentication: Authentication?, idempotencyKey: String?, command: DocumentUploadCommand?): DocumentView {
        authorize(authentication, command?.institutionId); DocumentValidator.validate(idempotencyKey, command)
        val actual = command!!; val checksum = DocumentValidator.sha256(actual.content!!); val intentHash = DocumentValidator.intentHash(actual)
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val prior = findByKey(connection, actual.institutionId!!, idempotencyKey!!)
                    val documentId = if (prior != null) {
                        handleExisting(connection, prior, actual.institutionId, idempotencyKey, intentHash) ?: return prior
                    } else {
                        val candidateId = UUID.randomUUID()
                        try {
                            insertPending(connection, candidateId, actual, idempotencyKey, intentHash, "${actual.institutionId}/$candidateId", checksum)
                            audit(connection, candidateId, actual.institutionId, "UPLOAD", "ACCEPTED")
                            connection.commit()
                            candidateId
                        } catch (uniqueViolation: SQLException) {
                            if (uniqueViolation.sqlState != "23505") throw uniqueViolation
                            rollback(connection)
                            val existing = findByKey(connection, actual.institutionId, idempotencyKey) ?: throw DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE)
                            handleExisting(connection, existing, actual.institutionId, idempotencyKey, intentHash) ?: return existing
                        }
                    }
                    val objectKey = "${actual.institutionId}/$documentId"
                    try { objectStore.put(objectKey, actual.content, actual.contentType!!) } catch (exception: DocumentException) { markFailed(documentId, exception.code.name); throw exception }
                    val state = when (virusScanner.scan(actual.content)) { ScanResult.CLEAN -> DocumentState.AVAILABLE; ScanResult.INFECTED -> DocumentState.QUARANTINED; ScanResult.UNAVAILABLE -> DocumentState.PENDING_SCAN }
                    if (state == DocumentState.QUARANTINED) objectStore.delete(objectKey)
                    updateScanState(documentId, actual, state, state.name)
                    return findById(documentId, actual.institutionId)
                } catch (exception: RuntimeException) { rollback(connection); throw exception } catch (exception: SQLException) { rollback(connection); throw exception }
            }
        } catch (_: SQLException) { throw DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE) }
    }

    fun download(authentication: Authentication?, institutionId: UUID?, documentId: UUID): DownloadCapability {
        authorize(authentication, institutionId)
        try { dataSource.connection.use { connection -> connection.prepareStatement("select object_key, state from documents where document_id = ? and institution_id = ?").use { statement -> statement.setObject(1, documentId); statement.setObject(2, institutionId); statement.executeQuery().use { result ->
            if (!result.next()) throw DocumentException(DocumentException.Code.NOT_FOUND)
            val state = DocumentState.valueOf(result.getString("state")); if (state != DocumentState.AVAILABLE) throw DocumentException(if (state == DocumentState.QUARANTINED) DocumentException.Code.QUARANTINED else DocumentException.Code.STORAGE_UNAVAILABLE)
            val capability = objectStore.issueDownload(documentId, result.getString("object_key"), DOWNLOAD_LIFETIME); if (!capability.expiresAt.isAfter(Instant.now())) throw DocumentException(DocumentException.Code.EXPIRED); audit(connection, documentId, institutionId!!, "DOWNLOAD", "SUCCESS"); return capability
        } } } } catch (_: SQLException) { throw DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE) }
    }

    fun findById(documentId: UUID, institutionId: UUID): DocumentView = try { dataSource.connection.use { connection -> findById(connection, documentId, institutionId) ?: throw DocumentException(DocumentException.Code.NOT_FOUND) } } catch (_: SQLException) { throw DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE) }

    private fun handleExisting(connection: Connection, existing: DocumentView, institutionId: UUID, idempotencyKey: String, intentHash: String): UUID? {
        if (intentHash != findIntentHash(connection, institutionId, idempotencyKey)) throw DocumentException(DocumentException.Code.IDEMPOTENCY_CONFLICT)
        connection.commit()
        return if (existing.state == DocumentState.AVAILABLE || existing.state == DocumentState.QUARANTINED) null else existing.documentId
    }
    private fun insertPending(connection: Connection, documentId: UUID, command: DocumentUploadCommand, idempotencyKey: String, intentHash: String, objectKey: String, checksum: String) { connection.prepareStatement("insert into documents(document_id, institution_id, owner_reference, filename, content_type, checksum_sha256, object_key, state, idempotency_key, intent_hash, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?, 'PENDING_SCAN', ?, ?, now(), now())").use { s -> s.setObject(1, documentId); s.setObject(2, command.institutionId); s.setString(3, command.ownerReference); s.setString(4, command.filename); s.setString(5, command.contentType); s.setString(6, checksum); s.setString(7, objectKey); s.setString(8, idempotencyKey); s.setString(9, intentHash); s.executeUpdate() } }
    private fun updateScanState(documentId: UUID, command: DocumentUploadCommand, state: DocumentState, detail: String) { try { dataSource.connection.use { connection -> connection.autoCommit = false; connection.prepareStatement("update documents set state = ?, scan_detail = ?, updated_at = now() where document_id = ?").use { s -> s.setString(1, state.name); s.setString(2, detail); s.setObject(3, documentId); s.executeUpdate() }; audit(connection, documentId, command.institutionId!!, "SCAN", state.name); if (state != DocumentState.PENDING_SCAN) insertScanEvent(connection, documentId, command, state); connection.commit() } } catch (_: SQLException) { throw DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE) } }
    private fun insertScanEvent(connection: Connection, documentId: UUID, command: DocumentUploadCommand, state: DocumentState) { val eventId = UUID.randomUUID(); val eventTime = Instant.now(); val expiresAt = eventTime.plus(Duration.ofDays(30)); val payload = "{\"specversion\":\"1.0\",\"id\":\"$eventId\",\"type\":\"document.scan.completed\",\"source\":\"document-service\",\"time\":\"$eventTime\",\"subject\":\"document/$documentId\",\"schemaVersion\":\"v1\",\"aggregateId\":\"$documentId\",\"institutionId\":\"${command.institutionId}\",\"actorId\":\"document-service\",\"correlationId\":\"$eventId\",\"causationId\":\"$eventId\",\"datacontenttype\":\"application/json\",\"data\":{\"documentId\":\"$documentId\",\"institutionId\":\"${command.institutionId}\",\"scanStatus\":\"${state.name}\",\"checksumSha256\":\"${command.checksumSha256!!.lowercase(Locale.ROOT)}\",\"ownerHash\":\"${DocumentValidator.sha256(command.ownerReference!!.toByteArray(StandardCharsets.UTF_8))}\",\"expiresAt\":\"$expiresAt\"}}"; connection.prepareStatement("insert into document_outbox(event_id, document_id, institution_id, event_type, payload, created_at) values (?, ?, ?, ?, cast(? as jsonb), now()) on conflict (document_id, event_type) do nothing").use { s -> s.setObject(1, eventId); s.setObject(2, documentId); s.setObject(3, command.institutionId); s.setString(4, "document.scan.completed"); s.setString(5, payload); s.executeUpdate() } }
    private fun markFailed(documentId: UUID, detail: String) { try { dataSource.connection.use { c -> c.prepareStatement("update documents set state = 'FAILED', scan_detail = ?, updated_at = now() where document_id = ?").use { s -> s.setString(1, detail); s.setObject(2, documentId); s.executeUpdate() } } } catch (_: SQLException) { } }
    private fun audit(connection: Connection, documentId: UUID, institutionId: UUID, action: String, outcome: String) { connection.prepareStatement("insert into document_audit(document_id, institution_id, action, outcome, created_at) values (?, ?, ?, ?, now())").use { s -> s.setObject(1, documentId); s.setObject(2, institutionId); s.setString(3, action); s.setString(4, outcome); s.executeUpdate() } }
    private fun findById(connection: Connection, documentId: UUID, institutionId: UUID): DocumentView? { connection.prepareStatement("select document_id, institution_id, owner_reference, filename, content_type, checksum_sha256, state from documents where document_id = ? and institution_id = ?").use { s -> s.setObject(1, documentId); s.setObject(2, institutionId); s.executeQuery().use { r -> return if (r.next()) read(r) else null } } }
    private fun findByKey(connection: Connection, institutionId: UUID, key: String): DocumentView? { connection.prepareStatement("select document_id, institution_id, owner_reference, filename, content_type, checksum_sha256, state from documents where institution_id = ? and idempotency_key = ?").use { s -> s.setObject(1, institutionId); s.setString(2, key); s.executeQuery().use { r -> return if (r.next()) read(r) else null } } }
    private fun findIntentHash(connection: Connection, institutionId: UUID, key: String): String { connection.prepareStatement("select intent_hash from documents where institution_id = ? and idempotency_key = ?").use { s -> s.setObject(1, institutionId); s.setString(2, key); s.executeQuery().use { r -> if (!r.next()) throw DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE); return r.getString(1) } } }
    private fun read(result: ResultSet) = DocumentView(result.getObject("document_id", UUID::class.java), result.getObject("institution_id", UUID::class.java), result.getString("owner_reference"), result.getString("filename"), result.getString("content_type"), result.getString("checksum_sha256"), DocumentState.valueOf(result.getString("state")), null)
    private fun rollback(connection: Connection) { try { connection.rollback() } catch (_: SQLException) { } }
    companion object {
        private val DOWNLOAD_LIFETIME = Duration.ofMinutes(5)
        @JvmStatic fun authorize(authentication: Authentication?, institutionId: UUID?) { if (authentication?.name.isNullOrBlank() || institutionId == null || authentication.attributes["institution_id"]?.toString()?.equals(institutionId.toString(), true) != true) throw DocumentException(DocumentException.Code.FORBIDDEN) }
    }
}
