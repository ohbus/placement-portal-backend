package com.subhrodip.placementportal.access

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.util.Locale
import java.util.UUID
import javax.sql.DataSource

@Singleton
open class InstitutionService(
    private val dataSource: DataSource,
    private val objectMapper: ObjectMapper,
    private val authorizationService: AuthorizationService
) {
    @Transactional
    open fun list(
        authentication: Authentication,
        requestedLimit: Int,
        cursor: String?,
        reason: String?,
        correlationId: UUID,
        traceparent: String?
    ): InstitutionPage {
        AccessReasonValidator.requireValid(reason)
        val limit = validateLimit(requestedLimit)
        val principal = authorizationService.principal(authentication)
        if (!principal.superAdmin) {
            throw AuthorizationService.AccessDeniedException(PlatformError.TOPOLOGY_SCOPE_DENIED)
        }
        if (!principal.mfaRecent) {
            throw AuthorizationService.AccessDeniedException(PlatformError.MFA_REQUIRED)
        }

        val after = parseCursor(cursor)
        val sql = if (after == null) {
            "select institution_id, name, type, awarding_institution_id, active from institutions order by institution_id limit ?"
        } else {
            "select institution_id, name, type, awarding_institution_id, active from institutions where institution_id > ? order by institution_id limit ?"
        }
        var items = ArrayList<Institution>()
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(sql).use { statement ->
                    if (after == null) {
                        statement.setInt(1, limit + 1)
                    } else {
                        statement.setObject(1, after)
                        statement.setInt(2, limit + 1)
                    }
                    statement.executeQuery().use { resultSet ->
                        while (resultSet.next()) {
                            items.add(readInstitution(resultSet))
                        }
                    }
                }
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
        val hasNext = items.size > limit
        if (hasNext) {
            items = ArrayList(items.subList(0, limit))
        }
        val nextCursor = if (hasNext) items[items.size - 1].institutionId().toString() else null
        val page = InstitutionPage(items, limit, nextCursor, hasNext)
        try {
            dataSource.connection.use { connection ->
                insertAudit(
                    connection,
                    authentication,
                    null,
                    "topology.institution.list",
                    "SUCCESS",
                    reason,
                    correlationId,
                    traceparent
                )
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
        return page
    }

    @Transactional
    open fun create(
        authentication: Authentication,
        command: InstitutionCommand?,
        idempotencyKey: String?,
        correlationId: UUID,
        causationId: UUID,
        traceparent: String?
    ): CreateResult {
        if (command == null) {
            throw InvalidRequestException(PlatformError.INVALID_REQUEST)
        }
        validate(command)
        authorizationService.requireGlobalMutation(authentication, command.reason)
        requireIdempotencyKey(idempotencyKey)
        val normalizedName = command.name!!.trim()
        val normalizedType = command.type!!.trim().uppercase(Locale.ROOT)
        val normalizedAwardingInstitution = command.awardingInstitutionId?.toString()
        val normalizedReason = command.reason!!.trim()
        val normalizedMfaAssurance = command.mfaAssurance!!.trim()
        val intentHash = PersistenceSupport.fingerprint(
            normalizedName,
            normalizedType,
            normalizedAwardingInstitution,
            normalizedReason,
            normalizedMfaAssurance
        )
        val institutionId = UUID.randomUUID()
        val institution = Institution(
            institutionId,
            normalizedName,
            normalizedType,
            command.awardingInstitutionId,
            true
        )
        val resultJson = try {
            objectMapper.writeValueAsString(institution)
        } catch (e: JsonProcessingException) {
            throw PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e)
        }

        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val prior = claimIdempotency(
                        connection,
                        "topology.institution.create",
                        "GLOBAL_PROVIDER",
                        null,
                        idempotencyKey,
                        intentHash,
                        resultJson
                    )
                    if (prior != null) {
                        connection.commit()
                        return try {
                            CreateResult(objectMapper.readValue(prior.resultJson, Institution::class.java), true)
                        } catch (e: JsonProcessingException) {
                            throw PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e)
                        }
                    }

                    validateAwardingInstitution(connection, institutionId, command)
                    insertInstitution(connection, institution)
                    val eventId = UUID.randomUUID().toString()
                    val event = eventPayload(eventId, institution, authentication, correlationId, causationId, traceparent)
                    PersistenceSupport.insertOutbox(
                        connection,
                        eventId,
                        "topology.institution.v1",
                        institutionId.toString(),
                        event,
                        correlationId,
                        traceparent
                    )
                    insertAudit(
                        connection,
                        authentication,
                        institution.institutionId(),
                        "topology.institution.create",
                        "SUCCESS",
                        command.reason,
                        correlationId,
                        traceparent
                    )
                    connection.commit()
                    return CreateResult(institution, false)
                } catch (e: RuntimeException) {
                    connection.rollback()
                    throw e
                } catch (e: SQLException) {
                    connection.rollback()
                    throw e
                }
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
    }

    private fun validate(command: InstitutionCommand?) {
        if (command == null || command.name.isNullOrBlank() || command.name.length > 200) {
            throw InvalidRequestException(PlatformError.INVALID_REQUEST)
        }
        if (command.type == null || command.type !in listOf("UNIVERSITY", "COLLEGE", "CAMPUS")) {
            throw InvalidRequestException(PlatformError.INVALID_REQUEST)
        }
        if (command.mfaAssurance != "MFA_RECENT") {
            throw InvalidRequestException(PlatformError.MFA_REQUIRED)
        }
    }

    internal open fun eventPayload(
        eventId: String,
        institution: Institution,
        authentication: Authentication,
        correlationId: UUID,
        causationId: UUID,
        traceparent: String?
    ): String {
        val event = LinkedHashMap<String, Any?>()
        event["specversion"] = "1.0"
        event["id"] = eventId
        event["type"] = "topology.institution.created"
        event["source"] = "platform-access-service"
        event["time"] = Instant.now().toString()
        event["subject"] = "institution"
        event["schemaVersion"] = "v1"
        event["aggregateId"] = institution.institutionId().toString()
        event["institutionId"] = institution.institutionId().toString()
        event["actorId"] = authentication.name
        event["correlationId"] = correlationId.toString()
        event["causationId"] = causationId.toString()
        event["datacontenttype"] = "application/json"
        event["dataschema"] = TOPOLOGY_EVENT_SCHEMA
        if (traceparent != null) {
            event["traceparent"] = traceparent
        }
        val data = LinkedHashMap<String, Any?>()
        data["institutionId"] = institution.institutionId().toString()
        data["name"] = institution.name()
        data["type"] = institution.type()
        data["awardingInstitutionId"] = institution.awardingInstitutionId()?.toString()
        data["active"] = institution.active()
        event["data"] = data
        return try {
            objectMapper.writeValueAsString(event)
        } catch (e: JsonProcessingException) {
            throw PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e)
        }
    }

    @Transactional(Transactional.TxType.REQUIRES_NEW)
    open fun recordDenied(
        authentication: Authentication,
        action: String,
        reason: String?,
        correlationId: UUID,
        traceparent: String?
    ) {
        authorizationService.principal(authentication)
        try {
            dataSource.connection.use { connection ->
                insertAudit(connection, authentication, null, action, "DENIED", reason, correlationId, traceparent)
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
    }

    data class CreateResult(val institution: Institution, val duplicate: Boolean) {
        fun institution(): Institution = institution
        fun duplicate(): Boolean = duplicate
    }

    private data class IdempotencyResult(val resultJson: String)

    class InvalidRequestException(error: PlatformError) : PlatformException(error) {
        companion object {
            private const val serialVersionUID = 1L
        }
    }

    class ConflictException(error: PlatformError) : PlatformException(error) {
        companion object {
            private const val serialVersionUID = 1L
        }
    }

    companion object {
        private const val MAX_PAGE_SIZE = 100
        private const val TOPOLOGY_EVENT_SCHEMA =
            "https://contracts.placementportal.local/json-schema/v1/topology-event.schema.json"

        private fun validateAwardingInstitution(
            connection: Connection,
            institutionId: UUID,
            command: InstitutionCommand
        ) {
            val awardingId = command.awardingInstitutionId ?: return
            if (institutionId == awardingId) {
                throw InvalidRequestException(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID)
            }
            connection.prepareStatement("select type, active from institutions where institution_id = ?")
                .use { statement ->
                    statement.setObject(1, awardingId)
                    statement.executeQuery().use { resultSet ->
                        if (!resultSet.next()) {
                            throw InvalidRequestException(PlatformError.INSTITUTION_NOT_FOUND)
                        }
                        if (!resultSet.getBoolean("active")) {
                            throw InvalidRequestException(PlatformError.INSTITUTION_INACTIVE)
                        }
                        if (resultSet.getString("type") != "UNIVERSITY") {
                            throw InvalidRequestException(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID)
                        }
                    }
                }
        }

        private fun insertInstitution(connection: Connection, institution: Institution) {
            connection.prepareStatement(
                "insert into institutions(institution_id, name, type, awarding_institution_id, active, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)"
            ).use { statement ->
                statement.setObject(1, institution.institutionId())
                statement.setString(2, institution.name())
                statement.setString(3, institution.type())
                statement.setObject(4, institution.awardingInstitutionId())
                statement.setBoolean(5, institution.active())
                val now = Timestamp.from(Instant.now())
                statement.setTimestamp(6, now)
                statement.setTimestamp(7, now)
                statement.executeUpdate()
            }
        }

        private fun claimIdempotency(
            connection: Connection,
            operation: String?,
            scopeType: String?,
            scopeInstitutionId: UUID?,
            key: String?,
            intentHash: String,
            resultJson: String
        ): IdempotencyResult? {
            if (operation.isNullOrBlank() || scopeType.isNullOrBlank() ||
                (scopeType == "INSTITUTION" && scopeInstitutionId == null) ||
                (scopeType == "GLOBAL_PROVIDER" && scopeInstitutionId != null)
            ) {
                throw InvalidRequestException(PlatformError.INVALID_REQUEST)
            }
            if (key == null || key.length < 8 || key.length > 128) {
                throw InvalidRequestException(PlatformError.IDEMPOTENCY_KEY_INVALID)
            }
            connection.prepareStatement(
                "insert into idempotency_records(operation, scope_type, scope_institution_id, idempotency_key, " +
                    "intent_hash, result_json, created_at) values (?, ?, ?, ?, ?, cast(? as jsonb), now()) " +
                    "on conflict do nothing"
            ).use { statement ->
                statement.setString(1, operation)
                statement.setString(2, scopeType)
                statement.setObject(3, scopeInstitutionId)
                statement.setString(4, key)
                statement.setString(5, intentHash)
                statement.setString(6, resultJson)
                if (statement.executeUpdate() == 1) {
                    return null
                }
            }
            connection.prepareStatement(
                "select intent_hash, result_json::text from idempotency_records where operation = ? " +
                    "and scope_type = ? and scope_institution_id is not distinct from ? and idempotency_key = ?"
            ).use { statement ->
                statement.setString(1, operation)
                statement.setString(2, scopeType)
                statement.setObject(3, scopeInstitutionId)
                statement.setString(4, key)
                statement.executeQuery().use { resultSet ->
                    if (!resultSet.next()) {
                        throw PlatformException(PlatformError.DATABASE_UNAVAILABLE)
                    }
                    if (intentHash != resultSet.getString("intent_hash")) {
                        throw ConflictException(PlatformError.IDEMPOTENCY_CONFLICT)
                    }
                    return IdempotencyResult(resultSet.getString("result_json"))
                }
            }
        }

        private fun requireIdempotencyKey(key: String?) {
            if (key == null || key.length < 8 || key.length > 128) {
                throw InvalidRequestException(PlatformError.IDEMPOTENCY_KEY_INVALID)
            }
        }

        private fun insertAudit(
            connection: Connection,
            authentication: Authentication,
            targetId: UUID?,
            action: String,
            outcome: String,
            reason: String?,
            correlationId: UUID,
            traceparent: String?
        ) {
            connection.prepareStatement(
                "insert into audit_records(audit_id, actor_id, actor_issuer, actor_subject, action, target_id, outcome, reason, correlation_id, traceparent, created_at, scope_type) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), 'GLOBAL_PROVIDER')"
            ).use { statement ->
                statement.setObject(1, UUID.randomUUID())
                statement.setString(2, authentication.name)
                statement.setString(3, authentication.attributes["iss"].toString())
                statement.setString(4, authentication.name)
                statement.setString(5, action)
                statement.setObject(6, targetId)
                statement.setString(7, outcome)
                statement.setString(8, reason)
                statement.setObject(9, correlationId)
                statement.setString(10, traceparent)
                statement.executeUpdate()
            }
        }

        private fun readInstitution(resultSet: ResultSet): Institution = Institution(
            resultSet.getObject("institution_id", UUID::class.java),
            resultSet.getString("name"),
            resultSet.getString("type"),
            resultSet.getObject("awarding_institution_id", UUID::class.java),
            resultSet.getBoolean("active")
        )

        private fun parseCursor(cursor: String?): UUID? {
            if (cursor.isNullOrBlank()) {
                return null
            }
            return try {
                UUID.fromString(cursor)
            } catch (_: IllegalArgumentException) {
                throw InvalidRequestException(PlatformError.INVALID_CURSOR)
            }
        }

        internal fun validateLimit(requestedLimit: Int): Int {
            if (requestedLimit < 1 || requestedLimit > MAX_PAGE_SIZE) {
                throw InvalidRequestException(PlatformError.PAGINATION_INVALID)
            }
            return requestedLimit
        }
    }
}
