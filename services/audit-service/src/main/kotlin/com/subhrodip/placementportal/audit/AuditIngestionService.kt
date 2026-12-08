package com.subhrodip.placementportal.audit

import io.micronaut.serde.annotation.Serdeable
import jakarta.inject.Singleton
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.sql.Connection
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.HexFormat
import java.util.UUID
import javax.sql.DataSource

/** Durable, append-only audit sink used by event consumers. */
@Singleton
open class AuditIngestionService(private val dataSource: DataSource) {
    open fun ingest(event: AuditEvent?): IngestResult {
        validate(event)
        val validEvent = requireNotNull(event)
        val eventId = requireNotNull(validEvent.eventId)
        val institutionId = requireNotNull(validEvent.institutionId)
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val existing = existingEvent(connection, eventId)
                    if (existing != null) {
                        val stored = storedPayloadHash(connection, existing)
                        if (stored != payloadHash(validEvent)) {
                            throw ConflictException("audit event identity conflicts with existing payload")
                        }
                        connection.rollback()
                        return IngestResult(IngestStatus.DUPLICATE, existing)
                    }
                    val previous = lockHead(connection, institutionId)
                    val payloadHash = payloadHash(validEvent)
                    val occurredAt = normalizedOccurredAt(validEvent.occurredAt!!)
                    val integrityHash = digest("$previous|$payloadHash|$occurredAt")
                    connection.prepareStatement(
                        """
                        insert into audit_events(event_id, actor_id_hash, institution_id, action, target_id,
                          outcome, occurred_at, correlation_id, reason_hash, retention_class, payload_hash,
                          previous_integrity_hash, integrity_hash, created_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """.trimIndent(),
                    ).use { statement ->
                        statement.setObject(1, eventId)
                        statement.setString(2, digest(validEvent.actorId!!))
                        statement.setObject(3, institutionId)
                        statement.setString(4, validEvent.action)
                        statement.setObject(5, validEvent.targetId)
                        statement.setString(6, validEvent.outcome)
                        statement.setTimestamp(7, Timestamp.from(occurredAt))
                        statement.setObject(8, validEvent.correlationId)
                        statement.setString(9, validEvent.reason?.let(::digest))
                        statement.setString(10, validEvent.retentionClass)
                        statement.setString(11, payloadHash)
                        statement.setString(12, previous)
                        statement.setString(13, integrityHash)
                        statement.setTimestamp(14, Timestamp.from(Instant.now()))
                        statement.executeUpdate()
                    }
                    connection.prepareStatement(
                        "update audit_integrity_heads set last_integrity_hash = ?, updated_at = now() where institution_id = ?",
                    ).use { statement ->
                        statement.setString(1, integrityHash)
                        statement.setObject(2, institutionId)
                        statement.executeUpdate()
                    }
                    connection.commit()
                    return IngestResult(IngestStatus.ACCEPTED, eventId)
                } catch (failure: RuntimeException) {
                    connection.rollback()
                    if (failure is AuditIngestionException) throw failure
                    throw AuditIngestionException("audit storage is unavailable", failure)
                } catch (failure: SQLException) {
                    connection.rollback()
                    if ("23505" == failure.sqlState) {
                        val stored = storedPayloadHash(connection, eventId)
                        if (stored.isNotEmpty()) {
                            if (stored != payloadHash(validEvent)) {
                                throw ConflictException("audit event identity conflicts with existing payload")
                            }
                            connection.rollback()
                            return IngestResult(IngestStatus.DUPLICATE, eventId)
                        }
                    }
                    throw AuditIngestionException("audit storage is unavailable", failure)
                }
            }
        } catch (failure: SQLException) {
            throw AuditIngestionException("audit storage is unavailable", failure)
        }
    }

    open fun search(institutionId: UUID?, action: String?, limit: Int): List<AuditEvent> =
        search(institutionId, null, null, action, null, null, null, limit)

    open fun search(
        institutionId: UUID?,
        actorHash: String?,
        targetId: UUID?,
        action: String?,
        outcome: String?,
        from: Instant?,
        to: Instant?,
        limit: Int,
    ): List<AuditEvent> = search(institutionId, actorHash, targetId, action, outcome, from, to, null, null, limit)

    open fun search(
        institutionId: UUID?,
        actorHash: String?,
        targetId: UUID?,
        action: String?,
        outcome: String?,
        from: Instant?,
        to: Instant?,
        correlationId: UUID?,
        cursor: String?,
        limit: Int,
    ): List<AuditEvent> {
        if (institutionId == null || limit !in 1..100) {
            throw IllegalArgumentException("bounded audit search is required")
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw IllegalArgumentException("audit time range is invalid")
        }
        val decoded = decodeCursor(cursor)
        val predicates = mutableListOf("institution_id = ?")
        val parameters = mutableListOf<Any>(institutionId)
        appendFilters(predicates, parameters, actorHash, targetId, action, outcome, from, to, correlationId, decoded)
        val query = "select event_id, actor_id_hash, institution_id, action, target_id, outcome, occurred_at, correlation_id, reason_hash, retention_class from audit_events where " +
            predicates.joinToString(" and ") + " order by occurred_at desc, event_id desc limit ?"
        return executeSearch(query, parameters, limit)
    }

    open fun searchGlobal(
        actorHash: String?,
        targetId: UUID?,
        action: String?,
        outcome: String?,
        from: Instant?,
        to: Instant?,
        limit: Int,
    ): List<AuditEvent> = searchGlobal(actorHash, targetId, action, outcome, from, to, null, null, limit)

    open fun searchGlobal(
        actorHash: String?,
        targetId: UUID?,
        action: String?,
        outcome: String?,
        from: Instant?,
        to: Instant?,
        correlationId: UUID?,
        cursor: String?,
        limit: Int,
    ): List<AuditEvent> {
        if (limit !in 1..100) {
            throw IllegalArgumentException("bounded audit search is required")
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw IllegalArgumentException("audit time range is invalid")
        }
        val decoded = decodeCursor(cursor)
        val predicates = mutableListOf<String>()
        val parameters = mutableListOf<Any>()
        appendFilters(predicates, parameters, actorHash, targetId, action, outcome, from, to, correlationId, decoded)
        val whereClause = if (predicates.isEmpty()) "" else " where ${predicates.joinToString(" and ")}"
        val query = "select event_id, actor_id_hash, institution_id, action, target_id, outcome, occurred_at, correlation_id, reason_hash, retention_class from audit_events" +
            whereClause + " order by occurred_at desc, event_id desc limit ?"
        return executeSearch(query, parameters, limit)
    }

    private fun executeSearch(query: String, parameters: List<Any>, limit: Int): List<AuditEvent> {
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(query).use { statement ->
                    var parameterIndex = 1
                    for (parameter in parameters) {
                        statement.setObject(parameterIndex++, parameter)
                    }
                    statement.setInt(parameterIndex, limit)
                    statement.executeQuery().use { results ->
                        val events = mutableListOf<AuditEvent>()
                        while (results.next()) {
                            events.add(
                                AuditEvent(
                                    results.getObject(1, UUID::class.java),
                                    results.getString(2),
                                    results.getObject(3, UUID::class.java),
                                    results.getString(4),
                                    results.getObject(5, UUID::class.java),
                                    results.getString(6),
                                    results.getTimestamp(7).toInstant(),
                                    results.getObject(8, UUID::class.java),
                                    null,
                                    results.getString(10),
                                ),
                            )
                        }
                        return events.toList()
                    }
                }
            }
        } catch (failure: SQLException) {
            throw AuditIngestionException("audit storage is unavailable", failure)
        }
    }

    /** Verifies the append-only chain and its durable head for one institution. */
    open fun verifyIntegrity(institutionId: UUID?): Boolean {
        if (institutionId == null) throw IllegalArgumentException("institution scope is required")
        var expectedPrevious = EMPTY_HASH
        try {
            dataSource.connection.use { connection ->
                val byPrevious = mutableMapOf<String, IntegrityRow>()
                var totalRows = 0
                connection.prepareStatement(
                    "select payload_hash, previous_integrity_hash, integrity_hash, occurred_at " +
                        "from audit_events where institution_id = ?",
                ).use { events ->
                    events.setObject(1, institutionId)
                    events.executeQuery().use { rows ->
                        while (rows.next()) {
                            totalRows++
                            val row = IntegrityRow(
                                rows.getString("payload_hash"),
                                rows.getString("previous_integrity_hash"),
                                rows.getString("integrity_hash"),
                                rows.getTimestamp("occurred_at").toInstant(),
                            )
                            if (byPrevious.putIfAbsent(row.previousHash, row) != null) return false
                        }
                    }
                }
                for (step in 0 until totalRows) {
                    val row = byPrevious[expectedPrevious] ?: return false
                    val calculated = digest("$expectedPrevious|${row.payloadHash}|${row.occurredAt}")
                    if (calculated != row.integrityHash) return false
                    expectedPrevious = row.integrityHash
                }
                connection.prepareStatement(
                    "select last_integrity_hash from audit_integrity_heads where institution_id = ?",
                ).use { head ->
                    head.setObject(1, institutionId)
                    head.executeQuery().use { result ->
                        return result.next() && expectedPrevious == result.getString(1)
                    }
                }
            }
        } catch (failure: SQLException) {
            throw AuditIngestionException("audit storage is unavailable", failure)
        }
    }

    private data class IntegrityRow(
        val payloadHash: String,
        val previousHash: String,
        val integrityHash: String,
        val occurredAt: Instant,
    )

    private data class Cursor(val occurredAt: Instant, val eventId: UUID)

    enum class IngestStatus { ACCEPTED, DUPLICATE }

    enum class Outcome { SUCCESS, DENIED }

    data class IngestResult(val status: IngestStatus, val eventId: UUID)

    @Serdeable
    data class AuditEvent(
        val eventId: UUID?,
        val actorId: String?,
        val institutionId: UUID?,
        val action: String?,
        val targetId: UUID?,
        val outcome: String?,
        val occurredAt: Instant?,
        val correlationId: UUID?,
        val reason: String?,
        val retentionClass: String?,
    )

    open class AuditIngestionException : RuntimeException {
        constructor(message: String) : super(message)
        constructor(message: String, cause: Throwable) : super(message, cause)

        companion object {
            private const val serialVersionUID = 1L
        }
    }

    class ConflictException(message: String) : AuditIngestionException(message) {
        companion object {
            private const val serialVersionUID = 1L
        }
    }

    companion object {
        private const val EMPTY_HASH = ""

        private fun appendFilters(
            predicates: MutableList<String>,
            parameters: MutableList<Any>,
            actorHash: String?,
            targetId: UUID?,
            action: String?,
            outcome: String?,
            from: Instant?,
            to: Instant?,
            correlationId: UUID?,
            decoded: Cursor?,
        ) {
            if (!actorHash.isNullOrBlank()) {
                predicates.add("actor_id_hash = ?")
                parameters.add(actorHash)
            }
            if (targetId != null) {
                predicates.add("target_id = ?")
                parameters.add(targetId)
            }
            if (!action.isNullOrBlank()) {
                predicates.add("action = ?")
                parameters.add(action)
            }
            if (!outcome.isNullOrBlank()) {
                predicates.add("outcome = ?")
                parameters.add(outcome)
            }
            if (from != null) {
                predicates.add("occurred_at >= ?")
                parameters.add(Timestamp.from(from))
            }
            if (to != null) {
                predicates.add("occurred_at <= ?")
                parameters.add(Timestamp.from(to))
            }
            if (correlationId != null) {
                predicates.add("correlation_id = ?")
                parameters.add(correlationId)
            }
            if (decoded != null) {
                predicates.add("(occurred_at, event_id) < (?, ?)")
                parameters.add(Timestamp.from(decoded.occurredAt))
                parameters.add(decoded.eventId)
            }
        }

        private fun decodeCursor(cursor: String?): Cursor? {
            if (cursor.isNullOrBlank()) return null
            return try {
                val decoded = String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8)
                val parts = decoded.split("|")
                if (parts.size != 2) throw IllegalArgumentException("invalid audit cursor")
                Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]))
            } catch (invalid: RuntimeException) {
                throw IllegalArgumentException("invalid audit cursor", invalid)
            }
        }

        @JvmStatic
        fun cursor(event: AuditEvent): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(
                "${event.occurredAt}|${event.eventId}".toByteArray(StandardCharsets.UTF_8),
            )

        private fun existingEvent(connection: Connection, eventId: UUID): UUID? {
            connection.prepareStatement("select event_id from audit_events where event_id = ?").use { statement ->
                statement.setObject(1, eventId)
                statement.executeQuery().use { result ->
                    return if (result.next()) result.getObject(1, UUID::class.java) else null
                }
            }
        }

        private fun storedPayloadHash(connection: Connection, eventId: UUID): String {
            connection.prepareStatement("select payload_hash from audit_events where event_id = ?").use { statement ->
                statement.setObject(1, eventId)
                statement.executeQuery().use { result ->
                    return if (result.next()) result.getString(1) else ""
                }
            }
        }

        private fun lockHead(connection: Connection, institutionId: UUID): String {
            connection.prepareStatement(
                "insert into audit_integrity_heads(institution_id, last_integrity_hash, updated_at) values (?, ?, now()) on conflict (institution_id) do nothing",
            ).use { insert ->
                insert.setObject(1, institutionId)
                insert.setString(2, EMPTY_HASH)
                insert.executeUpdate()
            }
            connection.prepareStatement(
                "select last_integrity_hash from audit_integrity_heads where institution_id = ? for update",
            ).use { select ->
                select.setObject(1, institutionId)
                select.executeQuery().use { result ->
                    if (!result.next()) throw AuditIngestionException("audit integrity head is missing")
                    return result.getString(1)
                }
            }
        }

        private fun payloadHash(event: AuditEvent): String =
            digest(
                "${event.eventId}|${event.actorId}|${event.institutionId}|${event.action}|${event.targetId}|" +
                    "${event.outcome}|${normalizedOccurredAt(event.occurredAt!!)}|${event.correlationId}|" +
                    "${event.reason}|${event.retentionClass}",
            )

        private fun normalizedOccurredAt(occurredAt: Instant): Instant = occurredAt.truncatedTo(ChronoUnit.MICROS)

        private fun digest(value: String): String =
            try {
                HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8)),
                )
            } catch (impossible: NoSuchAlgorithmException) {
                throw IllegalStateException(impossible)
            }

        private fun validate(event: AuditEvent?) {
            if (event == null || event.eventId == null || event.actorId.isNullOrBlank() ||
                event.actorId.contains("@") || event.institutionId == null || event.action.isNullOrBlank() ||
                event.targetId == null || event.outcome.isNullOrBlank() || event.occurredAt == null ||
                event.correlationId == null || event.retentionClass.isNullOrBlank()
            ) {
                throw IllegalArgumentException("audit event is incomplete or contains unsafe identity data")
            }
        }
    }
}
