package com.subhrodip.placementportal.access

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.subhrodip.placementportal.errors.ErrorCatalog
import com.subhrodip.placementportal.errors.ErrorDefinition
import com.subhrodip.placementportal.errors.GovernedException
import io.micronaut.configuration.kafka.annotation.KafkaListener
import io.micronaut.configuration.kafka.annotation.OffsetReset
import io.micronaut.configuration.kafka.annotation.Topic
import io.micronaut.scheduling.annotation.Scheduled
import io.micronaut.security.authentication.Authentication
import jakarta.transaction.Transactional
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.sql.Connection
import java.sql.SQLException
import java.time.Instant
import java.time.OffsetDateTime
import java.util.HexFormat
import java.util.UUID
import java.util.regex.Pattern
import javax.sql.DataSource

@KafkaListener(groupId = "platform-access-authorization", offsetReset = OffsetReset.EARLIEST)
open class AuthorizationProjectionListener(
    private val dataSource: DataSource,
    private val objectMapper: ObjectMapper,
    private val authorizationService: AuthorizationService
) {
    @Topic("identity.membership.v1")
    @Transactional
    open fun membershipChanged(payload: String?) {
        project(payload, "membership")
    }

    @Topic("identity.role.v1")
    @Transactional
    open fun roleChanged(payload: String?) {
        project(payload, "role")
    }

    @Topic("identity.permission.v1")
    @Transactional
    open fun permissionChanged(payload: String?) {
        project(payload, "permission")
    }

    @Scheduled(fixedDelay = "\${placementportal.authorization-projection.heartbeat-interval:2m}")
    @Transactional
    internal open fun heartbeatWatermarks() {
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "update authorization_projection_watermarks set updated_at = now() " +
                        "where consumer = ? and stream in ('membership', 'role', 'permission')"
                ).use { statement ->
                    statement.setString(1, CONSUMER)
                    statement.executeUpdate()
                }
            }
        } catch (_: SQLException) {
            // Best-effort heartbeat; AuthorizationService still fails closed if DB is unavailable or watermarks remain stale.
        }
    }

    @Scheduled(fixedDelay = "\${placementportal.authorization-projection.retry-interval:1s}")
    @Transactional
    internal open fun retryDueProjections() {
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    for (retry in selectDueRetries(connection)) {
                        val kind = projectionKind(retry.topic)
                        if (kind == null) {
                            deadLetterRetry(connection, retry, retry.eventId)
                            continue
                        }
                        val event = try {
                            validate(retry.payload, kind)
                        } catch (_: Exception) {
                            deadLetterRetry(connection, retry, extractContext(retry.payload).eventId)
                            continue
                        }
                        val savepoint = connection.setSavepoint()
                        try {
                            projectOnConnection(connection, event, retry.payload!!, kind)
                            if (savepoint != null) {
                                connection.releaseSavepoint(savepoint)
                            }
                        } catch (e: SQLException) {
                            rollback(connection, e)
                            recordFailureOrDatabaseUnavailable(
                                event,
                                retry.topic,
                                retry.payload!!,
                                ErrorCatalog.DATABASE_UNAVAILABLE
                            )
                            throw GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e)
                        } catch (e: GovernedException) {
                            if (ErrorCatalog.DATABASE_UNAVAILABLE == e.definition()) {
                                rollback(connection, e)
                                recordFailureOrDatabaseUnavailable(
                                    event,
                                    retry.topic,
                                    retry.payload!!,
                                    ErrorCatalog.DATABASE_UNAVAILABLE
                                )
                                throw e
                            }
                            if (savepoint != null) {
                                connection.rollback(savepoint)
                            }
                            recordFailure(connection, event, retry.topic, retry.payload!!, e.definition())
                            if (savepoint != null) {
                                connection.releaseSavepoint(savepoint)
                            }
                        } catch (_: Exception) {
                            if (savepoint != null) {
                                connection.rollback(savepoint)
                            }
                            recordFailure(connection, event, retry.topic, retry.payload!!, ErrorCatalog.EVENT_CORRUPT)
                            if (savepoint != null) {
                                connection.releaseSavepoint(savepoint)
                            }
                        }
                    }
                    connection.commit()
                } catch (e: SQLException) {
                    rollback(connection, e)
                    throw GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e)
                } catch (e: RuntimeException) {
                    rollback(connection, e)
                    throw e
                }
            }
        } catch (e: SQLException) {
            throw GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e)
        }
    }

    private fun selectDueRetries(connection: Connection): List<RetryRow> {
        val retries = ArrayList<RetryRow>()
        connection.prepareStatement(
            "select event_id, topic, payload::text from inbox_events " +
                "where consumer=? and retry_status='RETRY_PENDING' " +
                "and next_retry_at <= now() order by next_retry_at " +
                "limit $RETRY_BATCH_SIZE for update skip locked"
        ).use { statement ->
            statement.setString(1, CONSUMER)
            statement.executeQuery().use { result ->
                while (result.next()) {
                    retries.add(
                        RetryRow(
                            result.getObject("event_id", UUID::class.java),
                            result.getString("topic"),
                            result.getString("payload")
                        )
                    )
                }
            }
        }
        return retries
    }

    private data class RetryRow(val eventId: UUID, val topic: String, val payload: String?)

    private data class ParsedContext(val eventId: UUID?, val correlationId: UUID?, val traceparent: String?)

    private data class ValidatedEvent(
        val eventId: UUID,
        val correlationId: UUID,
        val traceparent: String?,
        val data: JsonNode
    )

    private fun project(payload: String?, kind: String) {
        val topic = "identity.$kind.v1"
        val event = try {
            validate(payload, kind)
        } catch (_: Exception) {
            val context = extractContext(payload)
            quarantine(
                payload,
                context.eventId,
                topic,
                ErrorCatalog.EVENT_CORRUPT,
                context.correlationId,
                context.traceparent
            )
            return
        }
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    projectOnConnection(connection, event, payload!!, kind)
                    connection.commit()
                } catch (e: SQLException) {
                    rollback(connection, e)
                    recordFailureOrDatabaseUnavailable(event, topic, payload!!, ErrorCatalog.DATABASE_UNAVAILABLE)
                    throw GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e)
                } catch (e: GovernedException) {
                    rollback(connection, e)
                    recordFailureOrDatabaseUnavailable(event, topic, payload!!, e.definition())
                    throw e
                } catch (e: Exception) {
                    rollback(connection, e)
                    recordFailureOrDatabaseUnavailable(event, topic, payload!!, ErrorCatalog.EVENT_CORRUPT)
                    throw GovernedException(ErrorCatalog.EVENT_CORRUPT, e)
                }
            }
        } catch (e: SQLException) {
            recordFailureOrDatabaseUnavailable(event, topic, payload!!, ErrorCatalog.DATABASE_UNAVAILABLE)
            throw GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e)
        }
    }

    private fun projectOnConnection(connection: Connection, event: ValidatedEvent, payload: String, kind: String) {
        val topic = "identity.$kind.v1"
        if (claim(connection, event.eventId, topic, payload, event.correlationId, event.traceparent)) {
            when (kind) {
                "membership" -> applyMembership(connection, event.data)
                "role" -> applyRole(connection, event.data)
                else -> applyPermission(connection, event.data)
            }
            connection.prepareStatement(
                "update inbox_events set retry_status='PROCESSED', processed_at=now(), processing_started_at=null, next_retry_at=null where event_id=? and consumer=?"
            ).use { statement ->
                statement.setObject(1, event.eventId)
                statement.setString(2, CONSUMER)
                statement.executeUpdate()
            }
            updateWatermark(connection, event.eventId, kind)
        }
    }

    private fun quarantine(
        payload: String?,
        eventId: UUID?,
        topic: String,
        definition: ErrorDefinition,
        correlationId: UUID?,
        traceparent: String?
    ) {
        val rawPayload = payload ?: ""
        val digest = payloadDigest(rawPayload)
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                insertQuarantine(
                    connection,
                    rawPayload,
                    eventId,
                    topic,
                    digest,
                    definition,
                    correlationId,
                    traceparent
                )
                connection.commit()
            }
        } catch (e: SQLException) {
            throw GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e)
        }
    }

    private fun validate(payload: String?, kind: String): ValidatedEvent {
        if (payload == null) {
            throw IllegalArgumentException("event payload is required")
        }
        val envelope: JsonNode? = objectMapper.factory.createParser(payload).use { parser ->
            val tree = objectMapper.readTree<JsonNode>(parser)
            if (parser.nextToken() != null) {
                throw IllegalArgumentException("event payload must contain one JSON value")
            }
            tree
        }
        if (envelope == null || !envelope.isObject) {
            throw IllegalArgumentException("event envelope must be an object")
        }
        rejectUnknownFields(envelope, ENVELOPE_FIELDS)
        requireConst(envelope, "specversion", "1.0")
        requireConst(envelope, "datacontenttype", "application/json")
        val eventId = requiredUuid(envelope, "id")
        requiredText(envelope, "source")
        requiredDateTime(envelope, "time")
        requiredText(envelope, "actorId")
        requiredUuid(envelope, "aggregateId")
        val institutionId = requiredUuid(envelope, "institutionId")
        val correlationId = requiredUuid(envelope, "correlationId")
        requiredUuid(envelope, "causationId")
        val traceparent = optionalTraceparent(envelope)
        val expectedType = "identity.$kind.changed"
        requireConst(envelope, "type", expectedType)
        requireConst(envelope, "subject", kind)
        requireConst(envelope, "schemaVersion", "v1")
        val data = envelope["data"]
        if (data == null || !data.isObject) {
            throw IllegalArgumentException("event data must be an object")
        }
        validateProjectionData(data, kind, institutionId)
        return ValidatedEvent(eventId, correlationId, traceparent, data)
    }

    private fun extractContext(payload: String?): ParsedContext {
        if (payload == null) {
            return ParsedContext(null, null, null)
        }
        return try {
            val envelope = objectMapper.readTree(payload)
            if (!envelope.isObject) {
                ParsedContext(null, null, null)
            } else {
                ParsedContext(
                    optionalUuid(envelope, "id"),
                    optionalUuid(envelope, "correlationId"),
                    optionalTraceparentForQuarantine(envelope)
                )
            }
        } catch (_: Exception) {
            ParsedContext(null, null, null)
        }
    }

    private fun recordFailureOrDatabaseUnavailable(
        event: ValidatedEvent,
        topic: String,
        payload: String,
        definition: ErrorDefinition
    ) {
        try {
            recordFailure(event, topic, payload, definition)
        } catch (failure: Exception) {
            throw GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, failure)
        }
    }

    private fun recordFailure(
        event: ValidatedEvent,
        topic: String,
        payload: String,
        definition: ErrorDefinition
    ) {
        dataSource.connection.use { connection ->
            connection.autoCommit = false
            try {
                recordFailure(connection, event, topic, payload, definition)
                connection.commit()
            } catch (e: SQLException) {
                rollback(connection, e)
                throw e
            }
        }
    }

    private fun recordFailure(
        connection: Connection,
        event: ValidatedEvent,
        topic: String,
        payload: String,
        definition: ErrorDefinition
    ) {
        val retryStatus: String
        connection.prepareStatement(
            """
            insert into inbox_events(
                event_id, consumer, topic, payload, attempts, max_attempts,
                retry_status, error_code, error_name, next_retry_at, last_failed_at, replay_eligible)
            values (?, ?, ?, cast(? as jsonb), 1, 5, 'RETRY_PENDING', ?, ?,
                    now() + interval '2 seconds', now(), true)
            on conflict (event_id, consumer) do update set
                topic = excluded.topic,
                payload = excluded.payload,
                attempts = inbox_events.attempts + 1,
                error_code = excluded.error_code,
                error_name = excluded.error_name,
                replay_eligible = true,
                last_failed_at = now(),
                retry_status = case
                    when inbox_events.attempts + 1 >= inbox_events.max_attempts
                        then 'DEAD_LETTERED'
                    else 'RETRY_PENDING'
                end,
                next_retry_at = case
                    when inbox_events.attempts + 1 >= inbox_events.max_attempts
                        then null
                    else now() + least(60, power(2, inbox_events.attempts)::integer) * interval '1 second'
                end,
                dead_lettered_at = case
                    when inbox_events.attempts + 1 >= inbox_events.max_attempts
                        then now()
                    else null
                end
            returning retry_status
            """.trimIndent()
        ).use { statement ->
            statement.setObject(1, event.eventId)
            statement.setString(2, CONSUMER)
            statement.setString(3, topic)
            statement.setString(4, payload)
            statement.setString(5, definition.code())
            statement.setString(6, definition.errorName())
            statement.executeQuery().use { result ->
                result.next()
                retryStatus = result.getString(1)
            }
        }
        if (retryStatus == "DEAD_LETTERED") {
            insertQuarantine(
                connection,
                payload,
                event.eventId,
                topic,
                payloadDigest(payload),
                definition,
                event.correlationId,
                event.traceparent
            )
        }
    }

    private fun deadLetterRetry(connection: Connection, retry: RetryRow, eventId: UUID?) {
        val rawPayload = retry.payload ?: ""
        val context = extractContext(retry.payload)
        val updated: Int
        connection.prepareStatement(
            """
            update inbox_events set attempts=least(max_attempts, greatest(attempts, 1)),
                retry_status='DEAD_LETTERED', next_retry_at=null, processing_started_at=null,
                dead_lettered_at=now(), error_code=?, error_name=?
            where event_id=? and consumer=? and retry_status='RETRY_PENDING'
            """.trimIndent()
        ).use { statement ->
            statement.setString(1, ErrorCatalog.EVENT_CORRUPT.code())
            statement.setString(2, ErrorCatalog.EVENT_CORRUPT.errorName())
            statement.setObject(3, retry.eventId)
            statement.setString(4, CONSUMER)
            updated = statement.executeUpdate()
        }
        if (updated == 1) {
            insertQuarantine(
                connection,
                rawPayload,
                eventId,
                retry.topic,
                payloadDigest(rawPayload),
                ErrorCatalog.EVENT_CORRUPT,
                context.correlationId,
                context.traceparent
            )
        }
    }

    private fun claim(
        connection: Connection,
        eventId: UUID,
        topic: String,
        payload: String,
        correlationId: UUID,
        traceparent: String?
    ): Boolean {
        var staleProcessing = false
        var claimed: Boolean
        connection.prepareStatement(
            "insert into inbox_events(event_id, consumer, topic, payload, processed_at, retry_status, " +
                "processing_started_at) values (?, ?, ?, cast(? as jsonb), null, 'PROCESSING', now()) " +
                "on conflict (event_id, consumer) do nothing"
        ).use { statement ->
            statement.setObject(1, eventId)
            statement.setString(2, CONSUMER)
            statement.setString(3, topic)
            statement.setString(4, payload)
            claimed = statement.executeUpdate() == 1
        }
        if (claimed) {
            return true
        }
        connection.prepareStatement(
            "select topic, payload::text, retry_status, next_retry_at, processing_started_at, attempts, max_attempts from inbox_events " +
                "where event_id=? and consumer=? for update"
        ).use { statement ->
            statement.setObject(1, eventId)
            statement.setString(2, CONSUMER)
            statement.executeQuery().use { result ->
                if (result.next()) {
                    val storedTopic = result.getString("topic")
                    val storedPayload = result.getString("payload")
                    val storedTree = if (storedPayload == null) null else objectMapper.readTree(storedPayload)
                    val incomingTree = objectMapper.readTree(payload)
                    if (topic != storedTopic || storedTree == null || storedTree != incomingTree) {
                        connection.prepareStatement(
                            "update inbox_events set retry_status='DEAD_LETTERED', next_retry_at=null, " +
                                "processing_started_at=null, dead_lettered_at=now(), error_code=?, error_name=? " +
                                "where event_id=? and consumer=?"
                        ).use { update ->
                            update.setString(1, ErrorCatalog.EVENT_CORRUPT.code())
                            update.setString(2, ErrorCatalog.EVENT_CORRUPT.errorName())
                            update.setObject(3, eventId)
                            update.setString(4, CONSUMER)
                            update.executeUpdate()
                        }
                        insertQuarantine(
                            connection,
                            payload,
                            eventId,
                            topic,
                            payloadDigest(payload),
                            ErrorCatalog.EVENT_CORRUPT,
                            correlationId,
                            traceparent
                        )
                    } else {
                        val retryStatus = result.getString("retry_status")
                        val nextRetryAt = result.getTimestamp("next_retry_at")
                        val processingStartedAt = result.getTimestamp("processing_started_at")
                        val attempts = result.getInt("attempts")
                        val maxAttempts = result.getInt("max_attempts")
                        val now = Instant.now()
                        staleProcessing = retryStatus == "PROCESSING" &&
                            processingStartedAt != null &&
                            !processingStartedAt.toInstant().plusSeconds(300).isAfter(now)
                        val unavailable = retryStatus == "PROCESSED" ||
                            retryStatus == "DEAD_LETTERED" ||
                            (retryStatus == "PROCESSING" &&
                                processingStartedAt != null &&
                                processingStartedAt.toInstant().plusSeconds(300).isAfter(now)) ||
                            (retryStatus == "RETRY_PENDING" &&
                                nextRetryAt != null &&
                                nextRetryAt.toInstant().isAfter(now))
                        if (staleProcessing && attempts + 1 >= maxAttempts) {
                            connection.prepareStatement(
                                "update inbox_events set attempts=?, retry_status='DEAD_LETTERED', " +
                                    "dead_lettered_at=now(), processing_started_at=null, next_retry_at=null, " +
                                    "replay_eligible=true, error_code=?, error_name=? " +
                                    "where event_id=? and consumer=?"
                            ).use { update ->
                                update.setInt(1, maxAttempts)
                                update.setString(2, ErrorCatalog.RETRY_EXHAUSTED.code())
                                update.setString(3, ErrorCatalog.RETRY_EXHAUSTED.errorName())
                                update.setObject(4, eventId)
                                update.setString(5, CONSUMER)
                                update.executeUpdate()
                            }
                            insertQuarantine(
                                connection,
                                payload,
                                eventId,
                                topic,
                                payloadDigest(payload),
                                ErrorCatalog.RETRY_EXHAUSTED,
                                correlationId,
                                traceparent
                            )
                        } else {
                            claimed = !unavailable
                        }
                    }
                }
            }
        }
        if (claimed) {
            connection.prepareStatement(
                "update inbox_events set attempts=attempts+?, topic=?, payload=cast(? as jsonb), processed_at=null, " +
                    "retry_status='PROCESSING', processing_started_at=now() " +
                    "where event_id=? and consumer=?"
            ).use { statement ->
                statement.setInt(1, if (staleProcessing) 1 else 0)
                statement.setString(2, topic)
                statement.setString(3, payload)
                statement.setObject(4, eventId)
                statement.setString(5, CONSUMER)
                claimed = statement.executeUpdate() == 1
            }
        }
        return claimed
    }

    private fun replay(eventId: UUID, auth: ReplayAuthorization) {
        try {
            auth.requireAuditable()
        } catch (e: GovernedException) {
            if (auth.hasAuditableContext()) {
                try {
                    dataSource.connection.use { connection ->
                        connection.autoCommit = false
                        insertReplayAudit(connection, eventId, auth, "DENIED")
                        connection.commit()
                    }
                } catch (auditFailure: SQLException) {
                    throw GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, auditFailure)
                }
            }
            throw e
        }
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                var deniedAuditCommitted = false
                try {
                    val row = findReplayRow(connection, eventId)
                    if (row == null) {
                        insertReplayAudit(connection, eventId, auth, "DENIED")
                        connection.commit()
                        deniedAuditCommitted = true
                        throw GovernedException(ErrorCatalog.EVENT_CORRUPT)
                    }
                    if (row.retryStatus != "DEAD_LETTERED") {
                        insertReplayAudit(connection, eventId, auth, "DENIED")
                        connection.commit()
                        deniedAuditCommitted = true
                        throw GovernedException(ErrorCatalog.DUPLICATE_EVENT)
                    }
                    if (!row.replayEligible) {
                        insertReplayAudit(connection, eventId, auth, "DENIED")
                        connection.commit()
                        deniedAuditCommitted = true
                        throw GovernedException(ErrorCatalog.EVENT_CORRUPT)
                    }

                    val kind = projectionKind(row.topic) ?: throw GovernedException(ErrorCatalog.EVENT_CORRUPT)
                    val event = validate(row.payload, kind)
                    if (event.eventId != eventId) {
                        throw GovernedException(ErrorCatalog.EVENT_CORRUPT)
                    }
                    connection.prepareStatement(
                        "update inbox_events set retry_status='PROCESSING', processing_started_at=now(), " +
                            "processed_at=null where event_id=? and consumer=? and retry_status='DEAD_LETTERED'"
                    ).use { statement ->
                        statement.setObject(1, eventId)
                        statement.setString(2, CONSUMER)
                        if (statement.executeUpdate() != 1) {
                            throw GovernedException(ErrorCatalog.DUPLICATE_EVENT)
                        }
                    }
                    when (kind) {
                        "membership" -> applyMembership(connection, event.data)
                        "role" -> applyRole(connection, event.data)
                        else -> applyPermission(connection, event.data)
                    }
                    connection.prepareStatement(
                        "update inbox_events set retry_status='PROCESSED', processed_at=now(), " +
                            "processing_started_at=null, next_retry_at=null where event_id=? and consumer=?"
                    ).use { statement ->
                        statement.setObject(1, eventId)
                        statement.setString(2, CONSUMER)
                        statement.executeUpdate()
                    }
                    updateWatermark(connection, eventId, kind)
                    connection.prepareStatement(
                        "update authorization_event_quarantine set retry_status='REPLAYED', replay_actor=?, " +
                            "replay_reason=?, replay_requested_at=coalesce(replay_requested_at, now()), " +
                            "replayed_at=now(), updated_at=now() " +
                            "where event_id=? and consumer=? and topic=? and raw_payload::jsonb = cast(? as jsonb) " +
                            "and retry_status='DEAD_LETTERED'"
                    ).use { statement ->
                        statement.setString(1, auth.actorId())
                        statement.setString(2, auth.reason())
                        statement.setObject(3, eventId)
                        statement.setString(4, CONSUMER)
                        statement.setString(5, row.topic)
                        statement.setString(6, row.payload)
                        statement.executeUpdate()
                    }
                    insertReplayAudit(connection, eventId, auth, "SUCCESS")
                    connection.commit()
                } catch (e: GovernedException) {
                    if (!deniedAuditCommitted) {
                        rollback(connection, e)
                        persistDeniedReplayAudit(eventId, auth)
                    }
                    throw e
                } catch (e: SQLException) {
                    rollback(connection, e)
                    val failure = GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e)
                    persistDeniedReplayAudit(eventId, auth)
                    throw failure
                } catch (e: Exception) {
                    rollback(connection, e)
                    val failure = GovernedException(ErrorCatalog.EVENT_CORRUPT, e)
                    persistDeniedReplayAudit(eventId, auth)
                    throw failure
                }
            }
        } catch (e: SQLException) {
            throw GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e)
        }
    }

    open fun replay(
        eventId: UUID,
        authentication: Authentication,
        reason: String?,
        correlationId: UUID?,
        traceparent: String?
    ) {
        replay(eventId, ReplayAuthorization(authentication, authorizationService, reason, correlationId, traceparent))
    }

    private data class ReplayRow(
        val topic: String,
        val payload: String,
        val retryStatus: String,
        val replayEligible: Boolean
    )

    private fun persistDeniedReplayAudit(eventId: UUID, auth: ReplayAuthorization) {
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    insertReplayAudit(connection, eventId, auth, "DENIED")
                    connection.commit()
                } catch (e: SQLException) {
                    rollback(connection, e)
                    throw GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e)
                }
            }
        } catch (e: SQLException) {
            throw GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e)
        }
    }

    companion object {
        private const val CONSUMER = "platform-access-authorization"
        private const val RETRY_BATCH_SIZE = 20
        private val UUID_PATTERN = Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
        private val DATE_TIME_PATTERN = Pattern.compile(
            "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?(?:Z|[+-]\\d{2}:\\d{2})$"
        )
        private val TRACEPARENT_PATTERN = Pattern.compile("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$")
        private val ENVELOPE_FIELDS = setOf(
            "specversion", "id", "type", "source", "time", "subject", "schemaVersion",
            "aggregateId", "institutionId", "actorId", "correlationId", "causationId",
            "datacontenttype", "traceparent", "data"
        )
        private val MEMBERSHIP_FIELDS = setOf("principalId", "institutionId", "roleId", "active")
        private val ROLE_FIELDS = setOf("roleId", "name", "active")
        private val PERMISSION_FIELDS = setOf("permissionId", "capability", "active")

        private fun projectionKind(topic: String): String? = when (topic) {
            "identity.membership.v1" -> "membership"
            "identity.role.v1" -> "role"
            "identity.permission.v1" -> "permission"
            else -> null
        }

        private fun insertQuarantine(
            connection: Connection,
            rawPayload: String,
            eventId: UUID?,
            topic: String,
            digest: String,
            definition: ErrorDefinition,
            correlationId: UUID?,
            traceparent: String?
        ) {
            connection.prepareStatement(
                """
                insert into authorization_event_quarantine(
                    quarantine_id, event_id, consumer, topic, raw_payload, payload_digest,
                    error_code, error_name, attempts, max_attempts, retry_status,
                    dead_lettered_at, correlation_id, traceparent, created_at, updated_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, 1, 5, 'DEAD_LETTERED', now(), ?, ?, now(), now())
                on conflict (consumer, topic, payload_digest) do update set
                    event_id = coalesce(excluded.event_id, authorization_event_quarantine.event_id),
                    raw_payload = excluded.raw_payload,
                    error_code = excluded.error_code,
                    error_name = excluded.error_name,
                    correlation_id = coalesce(excluded.correlation_id, authorization_event_quarantine.correlation_id),
                    traceparent = coalesce(excluded.traceparent, authorization_event_quarantine.traceparent),
                    attempts = least(authorization_event_quarantine.attempts + 1,
                        authorization_event_quarantine.max_attempts),
                    retry_status = 'DEAD_LETTERED',
                    dead_lettered_at = coalesce(authorization_event_quarantine.dead_lettered_at, now()),
                    updated_at = now()
                """.trimIndent()
            ).use { statement ->
                statement.setObject(1, UUID.randomUUID())
                statement.setObject(2, eventId)
                statement.setString(3, CONSUMER)
                statement.setString(4, topic)
                statement.setString(5, rawPayload)
                statement.setString(6, digest)
                statement.setString(7, definition.code())
                statement.setString(8, definition.errorName())
                statement.setObject(9, correlationId)
                statement.setString(10, traceparent)
                statement.executeUpdate()
            }
        }

        private fun payloadDigest(payload: String): String {
            return try {
                HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(StandardCharsets.UTF_8))
                )
            } catch (e: NoSuchAlgorithmException) {
                throw IllegalStateException("SHA-256 is unavailable", e)
            }
        }

        private fun validateProjectionData(data: JsonNode, kind: String, envelopeInstitutionId: UUID) {
            when (kind) {
                "membership" -> {
                    rejectUnknownFields(data, MEMBERSHIP_FIELDS)
                    requiredUuid(data, "principalId")
                    val dataInstitutionId = requiredUuid(data, "institutionId")
                    if (envelopeInstitutionId != dataInstitutionId) {
                        throw IllegalArgumentException("event institution scope mismatch")
                    }
                    requiredUuid(data, "roleId")
                    requiredBoolean(data, "active")
                }

                "role" -> {
                    rejectUnknownFields(data, ROLE_FIELDS)
                    requiredUuid(data, "roleId")
                    requiredText(data, "name")
                    requiredBoolean(data, "active")
                }

                else -> {
                    rejectUnknownFields(data, PERMISSION_FIELDS)
                    requiredUuid(data, "permissionId")
                    requiredText(data, "capability")
                    requiredBoolean(data, "active")
                }
            }
        }

        private fun rejectUnknownFields(node: JsonNode, allowedFields: Set<String>) {
            node.fieldNames().forEachRemaining { field ->
                if (field !in allowedFields) {
                    throw IllegalArgumentException("unknown event field")
                }
            }
        }

        private fun requireConst(node: JsonNode, field: String, expected: String) {
            val value = node[field]
            if (value == null || !value.isTextual || expected != value.textValue()) {
                throw IllegalArgumentException("invalid event constant")
            }
        }

        private fun requiredDateTime(node: JsonNode, field: String): String {
            val value = requiredText(node, field)
            if (!DATE_TIME_PATTERN.matcher(value).matches()) {
                throw IllegalArgumentException("invalid date-time")
            }
            try {
                OffsetDateTime.parse(value)
            } catch (e: RuntimeException) {
                throw IllegalArgumentException("invalid date-time", e)
            }
            return value
        }

        private fun optionalTraceparent(node: JsonNode): String? {
            val value = node["traceparent"] ?: return null
            if (!value.isTextual || !TRACEPARENT_PATTERN.matcher(value.textValue()).matches()) {
                throw IllegalArgumentException("invalid traceparent")
            }
            return value.textValue()
        }

        private fun optionalUuid(node: JsonNode, field: String): UUID? {
            val value = node[field]
            if (value == null || !value.isTextual || !UUID_PATTERN.matcher(value.textValue()).matches()) {
                return null
            }
            return UUID.fromString(value.textValue())
        }

        private fun optionalTraceparentForQuarantine(node: JsonNode): String? {
            val value = node["traceparent"]
            return if (value != null && value.isTextual && TRACEPARENT_PATTERN.matcher(value.textValue()).matches()) {
                value.textValue()
            } else {
                null
            }
        }

        private fun requiredUuid(node: JsonNode, field: String): UUID {
            val value = node[field]
            if (value == null || !value.isTextual || !UUID_PATTERN.matcher(value.textValue()).matches()) {
                throw IllegalArgumentException("missing UUID field: $field")
            }
            return UUID.fromString(value.textValue())
        }

        private fun requiredText(node: JsonNode, field: String): String {
            val value = node[field]
            if (value == null || !value.isTextual || value.textValue().isEmpty()) {
                throw IllegalArgumentException("missing text field: $field")
            }
            return value.textValue()
        }

        private fun requiredBoolean(node: JsonNode, field: String): Boolean {
            val value = node[field]
            if (value == null || !value.isBoolean) {
                throw IllegalArgumentException("missing boolean field: $field")
            }
            return value.booleanValue()
        }

        private fun findReplayRow(connection: Connection, eventId: UUID): ReplayRow? {
            connection.prepareStatement(
                "select topic, payload::text, retry_status, replay_eligible from inbox_events " +
                    "where event_id=? and consumer=? for update"
            ).use { statement ->
                statement.setObject(1, eventId)
                statement.setString(2, CONSUMER)
                statement.executeQuery().use { result ->
                    return if (result.next()) {
                        ReplayRow(
                            result.getString("topic"),
                            result.getString("payload"),
                            result.getString("retry_status"),
                            result.getBoolean("replay_eligible")
                        )
                    } else {
                        null
                    }
                }
            }
        }

        private fun insertReplayAudit(
            connection: Connection,
            eventId: UUID,
            auth: ReplayAuthorization,
            outcome: String
        ) {
            connection.prepareStatement(
                """
                insert into audit_records(audit_id, actor_id, actor_issuer, actor_subject, action, target_id,
                    outcome, reason, correlation_id, traceparent, created_at, scope_type)
                values (?, ?, ?, ?, 'authorization.projection.replay', ?, ?, ?, ?, ?, now(), 'GLOBAL_PROVIDER')
                """.trimIndent()
            ).use { statement ->
                statement.setObject(1, UUID.randomUUID())
                statement.setString(2, auth.actorId())
                statement.setString(3, auth.issuer())
                statement.setString(4, auth.subject())
                statement.setObject(5, eventId)
                statement.setString(6, outcome)
                statement.setString(7, auth.reason())
                statement.setObject(8, auth.correlationId())
                statement.setString(9, auth.traceparent())
                statement.executeUpdate()
            }
        }

        private fun rollback(connection: Connection, failure: Exception) {
            try {
                connection.rollback()
            } catch (rollbackFailure: SQLException) {
                failure.addSuppressed(rollbackFailure)
            }
        }

        private fun updateWatermark(connection: Connection, eventId: UUID, stream: String) {
            connection.prepareStatement(
                """
                insert into authorization_projection_watermarks(consumer, stream, last_event_id, updated_at)
                values (?, ?, ?, now())
                on conflict (consumer, stream) do update set last_event_id = excluded.last_event_id,
                    updated_at = excluded.updated_at
                """.trimIndent()
            ).use { statement ->
                statement.setString(1, CONSUMER)
                statement.setString(2, stream)
                statement.setObject(3, eventId)
                statement.executeUpdate()
            }
        }

        private fun applyMembership(connection: Connection, data: JsonNode) {
            val principalId = requiredUuid(data, "principalId")
            val institutionId = requiredUuid(data, "institutionId")
            val roleId = requiredUuid(data, "roleId")
            val active = requiredBoolean(data, "active")
            connection.prepareStatement(
                """
                insert into memberships(membership_id, principal_id, institution_id, role_id, active, created_at)
                values (?, ?, ?, ?, ?, now())
                on conflict (principal_id, institution_id, role_id) do update set active = excluded.active
                """.trimIndent()
            ).use { statement ->
                statement.setObject(1, UUID.randomUUID())
                statement.setObject(2, principalId)
                statement.setObject(3, institutionId)
                statement.setObject(4, roleId)
                statement.setBoolean(5, active)
                statement.executeUpdate()
            }
        }

        private fun applyRole(connection: Connection, data: JsonNode) {
            connection.prepareStatement(
                """
                insert into roles(role_id, name, active) values (?, ?, ?)
                on conflict (role_id) do update set name = excluded.name, active = excluded.active
                """.trimIndent()
            ).use { statement ->
                statement.setObject(1, requiredUuid(data, "roleId"))
                statement.setString(2, requiredText(data, "name"))
                statement.setBoolean(3, requiredBoolean(data, "active"))
                statement.executeUpdate()
            }
        }

        private fun applyPermission(connection: Connection, data: JsonNode) {
            connection.prepareStatement(
                """
                insert into permissions(permission_id, capability, active) values (?, ?, ?)
                on conflict (permission_id) do update set capability = excluded.capability, active = excluded.active
                """.trimIndent()
            ).use { statement ->
                statement.setObject(1, requiredUuid(data, "permissionId"))
                statement.setString(2, requiredText(data, "capability"))
                statement.setBoolean(3, requiredBoolean(data, "active"))
                statement.executeUpdate()
            }
        }
    }
}
