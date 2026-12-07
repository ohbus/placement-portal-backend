package com.subhrodip.placementportal.access

import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import java.nio.charset.StandardCharsets
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.sql.DataSource

@Singleton
open class AuditSearchService(
    private val dataSource: DataSource,
    private val authorizationService: AuthorizationService
) {
    @Transactional
    open fun search(
        authentication: Authentication,
        requestedLimit: Int,
        cursor: String?,
        fromValue: String?,
        toValue: String?,
        actorIssuer: String?,
        actorSubject: String?,
        action: String?,
        outcome: String?,
        correlationId: UUID?,
        traceparent: String?,
        institutionId: UUID?,
        scope: String?,
        reason: String?,
        requestCorrelation: UUID,
        requestTraceparent: String?
    ): AuditPage {
        validateTraceparent(traceparent)
        authorizationService.requireGlobalRead(authentication, reason)
        val limit = validateLimit(requestedLimit)
        val from = parseInstant(fromValue)
        val to = parseInstant(toValue)
        if (!to.isAfter(from) || Duration.between(from, to) > MAX_RANGE) {
            throw PlatformException(PlatformError.INVALID_REQUEST)
        }
        validateText(actorIssuer, 500)
        validateText(actorSubject, 500)
        validateText(action, 200)
        if (outcome != null && outcome != "SUCCESS" && outcome != "DENIED") {
            throw PlatformException(PlatformError.INVALID_REQUEST)
        }
        if (scope != null && scope != "GLOBAL_PROVIDER" && scope != "INSTITUTION") {
            throw PlatformException(PlatformError.INVALID_REQUEST)
        }
        val effectiveScope = scope ?: "GLOBAL_PROVIDER"
        if ((effectiveScope == "GLOBAL_PROVIDER" && institutionId != null) ||
            (effectiveScope == "INSTITUTION" && institutionId == null)
        ) {
            throw PlatformException(PlatformError.INVALID_REQUEST)
        }
        val after = parseCursor(cursor)

        val parameters = ArrayList<Any>()
        val sql = StringBuilder(
            """
            select audit_id, actor_issuer, actor_subject, actor_id, action, outcome, target_id,
                   scope_type, scope_institution_id, correlation_id, traceparent, created_at
            from audit_records
            where scope_type is not null and actor_issuer is not null and actor_subject is not null
                and created_at >= ? and created_at < ?
            """.trimIndent()
        )
        parameters.add(from)
        parameters.add(to)
        appendFilter(sql, parameters, "actor_issuer", actorIssuer)
        appendFilter(sql, parameters, "actor_subject", actorSubject)
        appendFilter(sql, parameters, "action", action)
        appendFilter(sql, parameters, "outcome", outcome)
        appendFilter(sql, parameters, "correlation_id", correlationId)
        appendFilter(sql, parameters, "traceparent", traceparent)
        appendFilter(sql, parameters, "scope_institution_id", institutionId)
        appendFilter(sql, parameters, "scope_type", effectiveScope)
        if (after != null) {
            sql.append(" and (created_at < ? or (created_at = ? and audit_id < ?))")
            parameters.add(after.createdAt)
            parameters.add(after.createdAt)
            parameters.add(after.auditId)
        }
        sql.append(" order by created_at desc, audit_id desc limit ?")
        parameters.add(limit + 1)

        var records = ArrayList<AuditRecord>()
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(sql.toString()).use { statement ->
                    bind(statement, parameters)
                    statement.executeQuery().use { result ->
                        while (result.next()) {
                            records.add(read(result))
                        }
                    }
                    val hasNext = records.size > limit
                    if (hasNext) {
                        records = ArrayList(records.subList(0, limit))
                    }
                    val nextCursor = if (hasNext) encodeCursor(records[records.size - 1]) else null
                    insertSearchAudit(connection, authentication, reason, requestCorrelation, requestTraceparent)
                    return AuditPage(records, limit, nextCursor, hasNext)
                }
            }
        } catch (exception: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, exception)
        }
    }

    @Transactional(Transactional.TxType.REQUIRES_NEW)
    open fun recordDenied(
        authentication: Authentication,
        reason: String?,
        correlationId: UUID,
        traceparent: String?
    ) {
        authorizationService.principal(authentication)
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    """
                    insert into audit_records(audit_id, actor_id, actor_issuer, actor_subject, action, outcome,
                        reason, correlation_id, traceparent, created_at, scope_type)
                    values (?, ?, ?, ?, 'audit.search', 'DENIED', ?, ?, ?, now(), 'GLOBAL_PROVIDER')
                    """.trimIndent()
                ).use { statement ->
                    statement.setObject(1, UUID.randomUUID())
                    statement.setString(2, authentication.name)
                    statement.setString(3, authentication.attributes["iss"].toString())
                    statement.setString(4, authentication.name)
                    statement.setString(5, reason)
                    statement.setObject(6, correlationId)
                    statement.setString(7, traceparent)
                    statement.executeUpdate()
                }
            }
        } catch (exception: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, exception)
        }
    }

    private data class Cursor(val createdAt: Instant, val auditId: UUID)

    companion object {
        private const val MAX_PAGE_SIZE = 100
        private val MAX_RANGE = Duration.ofDays(31)

        private fun validateLimit(requestedLimit: Int): Int {
            if (requestedLimit < 1 || requestedLimit > MAX_PAGE_SIZE) {
                throw PlatformException(PlatformError.PAGINATION_INVALID)
            }
            return requestedLimit
        }

        private fun parseInstant(value: String?): Instant {
            if (value.isNullOrBlank()) {
                throw PlatformException(PlatformError.INVALID_REQUEST)
            }
            return try {
                Instant.parse(value)
            } catch (_: RuntimeException) {
                throw PlatformException(PlatformError.INVALID_REQUEST)
            }
        }

        private fun validateText(value: String?, maxLength: Int) {
            if (value != null && (value.isBlank() || value.length > maxLength)) {
                throw PlatformException(PlatformError.INVALID_REQUEST)
            }
        }

        private fun validateTraceparent(value: String?) {
            if (value != null && !PlatformContextValidator.validTraceparent(value)) {
                throw PlatformException(PlatformError.INVALID_REQUEST)
            }
        }

        private fun parseCursor(value: String?): Cursor? {
            if (value.isNullOrBlank()) {
                return null
            }
            return try {
                val decoded = String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8)
                val parts = decoded.split("|")
                if (parts.size != 2) {
                    throw IllegalArgumentException()
                }
                Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]))
            } catch (_: RuntimeException) {
                throw PlatformException(PlatformError.INVALID_CURSOR)
            }
        }

        private fun encodeCursor(record: AuditRecord): String {
            val value = "${record.createdAt()}|${record.auditId()}"
            return Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(StandardCharsets.UTF_8))
        }

        private fun appendFilter(sql: StringBuilder, parameters: MutableList<Any>, column: String, value: Any?) {
            if (value != null && (value !is String || value.isNotBlank())) {
                sql.append(" and ").append(column).append(" = ?")
                parameters.add(value)
            }
        }

        private fun bind(statement: PreparedStatement, parameters: List<Any>) {
            for (index in parameters.indices) {
                val parameter = parameters[index]
                if (parameter is Instant) {
                    statement.setTimestamp(index + 1, Timestamp.from(parameter))
                } else {
                    statement.setObject(index + 1, parameter)
                }
            }
        }

        private fun read(result: ResultSet): AuditRecord = AuditRecord(
            result.getObject("audit_id", UUID::class.java),
            result.getString("actor_issuer"),
            result.getString("actor_subject") ?: result.getString("actor_id"),
            result.getString("action"),
            result.getString("outcome"),
            result.getObject("target_id", UUID::class.java),
            result.getString("scope_type"),
            result.getObject("scope_institution_id", UUID::class.java),
            result.getObject("correlation_id", UUID::class.java),
            result.getString("traceparent"),
            result.getTimestamp("created_at").toInstant()
        )

        private fun insertSearchAudit(
            connection: Connection,
            authentication: Authentication,
            reason: String?,
            correlationId: UUID,
            traceparent: String?
        ) {
            connection.prepareStatement(
                """
                insert into audit_records(audit_id, actor_id, actor_issuer, actor_subject, action, outcome,
                    reason, correlation_id, traceparent, created_at, scope_type)
                values (?, ?, ?, ?, 'audit.search', 'SUCCESS', ?, ?, ?, now(), 'GLOBAL_PROVIDER')
                """.trimIndent()
            ).use { statement ->
                statement.setObject(1, UUID.randomUUID())
                statement.setString(2, authentication.name)
                statement.setString(3, authentication.attributes["iss"].toString())
                statement.setString(4, authentication.name)
                statement.setString(5, reason)
                statement.setObject(6, correlationId)
                statement.setString(7, traceparent)
                statement.executeUpdate()
            }
        }
    }
}
