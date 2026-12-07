package com.subhrodip.placementportal.access

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.subhrodip.placementportal.errors.ErrorCatalog
import com.subhrodip.placementportal.errors.ErrorDefinition
import com.subhrodip.placementportal.errors.GovernedException
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Savepoint
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

internal class AuthorizationProjectionListenerDeepTest {
    @Test
    fun duplicateTerminalAndInFlightEventsNeverMutateRoles() {
        for (status in listOf("PROCESSED", "DEAD_LETTERED", "PROCESSING", "RETRY_PENDING")) {
            val db = Database()
            db.status = status
            db.processing = Timestamp.from(Instant.now())
            db.nextRetry = Timestamp.from(Instant.now().plusSeconds(3600))
            db.listener().roleChanged(payload())
            assertFalse(db.has("insert into roles"), status)
            assertEquals(1, db.commits, status)
        }
        val missing = Database()
        missing.rowExists = false
        missing.listener().roleChanged(payload())
        assertFalse(missing.has("insert into roles"))
    }

    @Test
    fun dueAndOrphanedClaimsResumeButStaleProcessingConsumesAttempt() {
        for (status in listOf("RETRY_PENDING", "PROCESSING", "READY")) {
            val db = Database()
            db.status = status
            db.listener().roleChanged(payload())
            assertTrue(db.has("insert into roles"), status)
            assertEquals(0, db.attemptIncrement, status)
        }
        val stale = Database()
        stale.status = "PROCESSING"
        stale.processing = Timestamp.from(Instant.now().minusSeconds(600))
        stale.listener().roleChanged(payload())
        assertEquals(1, stale.attemptIncrement)
        assertTrue(stale.has("insert into roles"))
        val expiredRetry = Database()
        expiredRetry.nextRetry = Timestamp.from(Instant.now().minusSeconds(60))
        expiredRetry.listener().roleChanged(payload())
        assertTrue(expiredRetry.has("insert into roles"))
    }

    @Test
    fun exhaustedStaleClaimIsQuarantinedWithoutApplyingProjection() {
        val db = Database()
        db.status = "PROCESSING"
        db.processing = Timestamp.from(Instant.now().minusSeconds(600))
        db.attempts = 4
        db.listener().roleChanged(payload())
        assertFalse(db.has("insert into roles"))
        assertTrue(db.has("replay_eligible=true"))
        assertTrue(db.has("insert into authorization_event_quarantine"))
        assertTrue(db.boundValues.contains(ErrorCatalog.RETRY_EXHAUSTED.code()))
    }

    @Test
    fun conflictingPayloadOrTopicIsQuarantinedAndNeverApplied() {
        for (conflict in 0 until 3) {
            val db = Database()
            if (conflict == 0) db.topic = "identity.permission.v1"
            if (conflict == 1) db.storedPayload = null
            if (conflict == 2) db.storedPayload = "{}"
            db.listener().roleChanged(payload())
            assertFalse(db.has("insert into roles"))
            assertTrue(db.has("insert into authorization_event_quarantine"))
            assertTrue(db.boundValues.contains(ErrorCatalog.EVENT_CORRUPT.code()))
        }
    }

    @Test
    fun lostClaimUpdateDoesNotApplyProjection() {
        val db = Database()
        db.resumeCount = 0
        db.listener().roleChanged(payload())
        assertFalse(db.has("insert into roles"))
    }

    @Test
    fun projectionFailuresArePersistedAndExhaustionIsQuarantined() {
        for (exhausted in listOf(false, true)) {
            val db = Database()
            db.insertCount = 1
            db.failSql = "insert into roles"
            db.failureStatus = if (exhausted) "DEAD_LETTERED" else "RETRY_PENDING"
            val failure = assertThrows(GovernedException::class.java) {
                db.listener().roleChanged(payload())
            }
            assertEquals(ErrorCatalog.DATABASE_UNAVAILABLE, failure.definition())
            assertTrue(db.has("returning retry_status"))
            assertEquals(exhausted, db.has("insert into authorization_event_quarantine"))
        }
    }

    @Test
    fun runtimeProjectionFailureIsGovernedAndFailureStorageOutageFailsClosed() {
        val db = Database()
        db.insertCount = 1
        db.runtimeFailure = true
        db.failSql = "insert into roles"
        assertEquals(
            ErrorCatalog.EVENT_CORRUPT,
            assertThrows(GovernedException::class.java) { db.listener().roleChanged(payload()) }.definition()
        )
        db.failFailureStorage = true
        assertEquals(
            ErrorCatalog.DATABASE_UNAVAILABLE,
            assertThrows(GovernedException::class.java) { db.listener().roleChanged(payload()) }.definition()
        )
    }

    @Test
    fun retrySchedulerDispatchesStreamsAndDeadLettersCorruptOrUnknownRows() {
        for (kind in listOf("role", "permission", "membership", "unknown")) {
            val db = Database()
            db.retryRows = listOf(
                mapOf(
                    "event_id" to ID,
                    "topic" to "identity.$kind.v1",
                    "payload" to if (kind == "role") payload() else "invalid"
                )
            )
            db.listener().retryDueProjections()
            if (kind == "role") assertTrue(db.has("insert into roles"))
            else assertTrue(db.has("insert into authorization_event_quarantine"))
        }
        val lost = Database()
        lost.deadLetterCount = 0
        lost.retryRows = listOf(mapOf("event_id" to ID, "topic" to "unknown", "payload" to "invalid"))
        lost.listener().retryDueProjections()
        assertFalse(lost.has("insert into authorization_event_quarantine"))
    }

    @Test
    fun retrySelectionAndDeadLetterDatabaseFailuresAreGoverned() {
        for (sql in listOf("select event_id, topic", "update inbox_events set attempts=least")) {
            val db = Database()
            db.failSql = sql
            db.retryRows = listOf(mapOf("event_id" to ID, "topic" to "unknown", "payload" to "invalid"))
            assertEquals(
                ErrorCatalog.DATABASE_UNAVAILABLE,
                assertThrows(GovernedException::class.java) { db.listener().retryDueProjections() }.definition()
            )
        }
    }

    @Test
    fun replayRejectsIneligibleMismatchedAndLostClaimsWithDeniedAudit() {
        for (scenario in listOf("pending", "ineligible", "unknown", "wrong-id", "malformed", "lost")) {
            val db = Database()
            db.status = "DEAD_LETTERED"
            if (scenario == "pending") db.status = "PROCESSED"
            if (scenario == "ineligible") db.replayEligible = false
            if (scenario == "unknown") db.topic = "unknown"
            if (scenario == "wrong-id") {
                db.storedPayload = payload().replace(ID.toString(), "00000000-0000-0000-0000-000000000999")
            }
            if (scenario == "malformed") db.storedPayload = "invalid"
            if (scenario == "lost") db.replayClaimCount = 0
            assertThrows(GovernedException::class.java) { replay(db) }
            assertTrue(db.boundValues.contains("DENIED"), scenario)
            assertFalse(db.has("insert into roles"), scenario)
        }
    }

    @Test
    fun replayAppliesAllStreamsAndRecordsSuccess() {
        for (kind in listOf("role", "permission", "membership")) {
            val db = Database()
            db.status = "DEAD_LETTERED"
            db.topic = "identity.$kind.v1"
            val event = MAPPER.readTree(payload()) as ObjectNode
            event.put("type", "identity.$kind.changed").put("subject", kind)
            val data = event.putObject("data")
            data.put("active", true)
            when (kind) {
                "membership" -> data.put("principalId", ID.toString()).put("institutionId", ID.toString())
                    .put("roleId", ID.toString())

                "permission" -> data.put("permissionId", ID.toString()).put("capability", "synthetic.read")
                else -> data.put("roleId", ID.toString()).put("name", "synthetic")
            }
            db.storedPayload = event.toString()
            replay(db)
            assertTrue(db.boundValues.contains("SUCCESS"), kind)
            assertTrue(db.has("retry_status='REPLAYED'"), kind)
        }
    }

    @Test
    fun replaySqlAndRuntimeFailuresRollbackAndAuditDenial() {
        for (runtime in listOf(false, true)) {
            val db = Database()
            db.status = "DEAD_LETTERED"
            db.failSql = "insert into roles"
            db.runtimeFailure = runtime
            db.rollbackFailure = true
            val failure = assertThrows(GovernedException::class.java) { replay(db) }
            assertEquals(
                if (runtime) ErrorCatalog.EVENT_CORRUPT else ErrorCatalog.DATABASE_UNAVAILABLE,
                failure.definition()
            )
            assertTrue(db.boundValues.contains("DENIED"))
        }
        val auditOutage = Database()
        auditOutage.status = "DEAD_LETTERED"
        auditOutage.replayEligible = false
        auditOutage.failSql = "insert into audit_records"
        assertEquals(
            ErrorCatalog.DATABASE_UNAVAILABLE,
            assertThrows(GovernedException::class.java) { replay(auditOutage) }.definition()
        )

        val deniedWithContext = Database()
        val unauthorized = Authentication.build(
            "synthetic-user",
            emptyList(),
            mapOf("iss" to "https://synthetic-issuer")
        )
        assertEquals(
            ErrorCatalog.ACCESS_DENIED,
            assertThrows(GovernedException::class.java) {
                deniedWithContext.listener().replay(ID, unauthorized, "synthetic replay", ID, null)
            }.definition()
        )
        assertTrue(deniedWithContext.boundValues.contains("DENIED"))

        val deniedWithoutCorrelation = Database()
        val missingCorrelationAdmin = Authentication.build(
            "synthetic-admin",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://synthetic-issuer",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "synthetic-test-only"
            )
        )
        assertEquals(
            ErrorCatalog.ACCESS_DENIED,
            assertThrows(GovernedException::class.java) {
                deniedWithoutCorrelation.listener().replay(ID, missingCorrelationAdmin, "synthetic replay", null, null)
            }.definition()
        )
        assertFalse(deniedWithoutCorrelation.boundValues.contains("DENIED"))

        val heartbeat = Database()
        heartbeat.listener().heartbeatWatermarks()
        assertTrue(heartbeat.has("update authorization_projection_watermarks"))
        heartbeat.failSql = "update authorization_projection_watermarks"
        heartbeat.listener().heartbeatWatermarks()
    }

    @Test
    fun nullRetryPayloadsAndLostCorruptClaimsAreHandledDurably() {
        for (topic in listOf("unknown", "identity.role.v1")) {
            val db = Database()
            val row = HashMap<String, Any?>()
            row["event_id"] = ID
            row["topic"] = topic
            row["payload"] = null
            db.retryRows = listOf(row)
            db.listener().retryDueProjections()
            assertTrue(db.has("insert into authorization_event_quarantine"))
        }
        val lost = Database()
        lost.deadLetterCount = 0
        lost.retryRows = listOf(mapOf("event_id" to ID, "topic" to "identity.role.v1", "payload" to "invalid"))
        lost.listener().retryDueProjections()
        assertFalse(lost.has("insert into authorization_event_quarantine"))
        lost.deadLetterCount = 1
        lost.failSql = "update inbox_events set attempts=least"
        assertEquals(
            ErrorCatalog.DATABASE_UNAVAILABLE,
            assertThrows(GovernedException::class.java) { lost.listener().retryDueProjections() }.definition()
        )
    }

    @Test
    fun retrySchedulerPropagatesDatabaseFailuresAndContainsGovernedCorruption() {
        for (databaseFailure in listOf(false, true)) {
            val db = Database()
            db.insertCount = 1
            db.retryRows = listOf(mapOf("event_id" to ID, "topic" to "identity.role.v1", "payload" to payload()))
            db.failSql = "insert into roles"
            db.governedFailure = !databaseFailure
            if (databaseFailure) {
                assertEquals(
                    ErrorCatalog.DATABASE_UNAVAILABLE,
                    assertThrows(GovernedException::class.java) { db.listener().retryDueProjections() }.definition()
                )
            } else {
                db.listener().retryDueProjections()
            }
            assertTrue(db.has("returning retry_status"))
        }
    }

    @Test
    fun retrySchedulerHandlesSavepointsRuntimeFailuresAndGovernedDatabaseUnavailable() {
        for (useSavepoint in listOf(false, true)) {
            val runtimeDb = Database()
            runtimeDb.useSavepoint = useSavepoint
            runtimeDb.retryRows = listOf(
                mapOf("event_id" to ID, "topic" to "identity.role.v1", "payload" to payload())
            )
            runtimeDb.failSql = "insert into roles"
            runtimeDb.runtimeFailure = true
            runtimeDb.listener().retryDueProjections()
            assertTrue(runtimeDb.has("returning retry_status"))
        }

        val savepointSuccess = Database()
        savepointSuccess.useSavepoint = true
        savepointSuccess.retryRows = listOf(
            mapOf("event_id" to ID, "topic" to "identity.role.v1", "payload" to payload())
        )
        savepointSuccess.listener().retryDueProjections()
        assertTrue(savepointSuccess.has("insert into roles"))

        val savepointGoverned = Database()
        savepointGoverned.useSavepoint = true
        savepointGoverned.retryRows = listOf(
            mapOf("event_id" to ID, "topic" to "identity.role.v1", "payload" to payload())
        )
        savepointGoverned.failSql = "insert into roles"
        savepointGoverned.governedFailure = true
        savepointGoverned.listener().retryDueProjections()
        assertTrue(savepointGoverned.has("returning retry_status"))

        val governedUnavailable = Database()
        governedUnavailable.retryRows = listOf(
            mapOf("event_id" to ID, "topic" to "identity.role.v1", "payload" to payload())
        )
        governedUnavailable.failSql = "insert into roles"
        governedUnavailable.governedFailure = true
        governedUnavailable.governedError = ErrorCatalog.DATABASE_UNAVAILABLE
        assertEquals(
            ErrorCatalog.DATABASE_UNAVAILABLE,
            assertThrows(GovernedException::class.java) {
                governedUnavailable.listener().retryDueProjections()
            }.definition()
        )
        assertTrue(governedUnavailable.has("returning retry_status"))
    }

    @Test
    fun mismatchedTenantUnknownEnvelopeAndInvalidDatesNeverProject() {
        val valid = MAPPER.readTree(payload()) as ObjectNode
        val malformed = ArrayList<ObjectNode>()
        malformed.add(valid.deepCopy().put("unknown", true))
        malformed.add(valid.deepCopy().put("time", "2026-13-01T00:00:00Z"))
        malformed.add(valid.deepCopy().put("time", "yesterday"))
        malformed.add(valid.deepCopy().putNull("traceparent"))
        malformed.add(valid.deepCopy().put("traceparent", "malformed"))
        val membership = valid.deepCopy().put("type", "identity.membership.changed")
            .put("subject", "membership")
        membership.putObject("data").put("principalId", ID.toString()).put("roleId", ID.toString())
            .put("institutionId", "00000000-0000-0000-0000-000000000999").put("active", true)
        val tenant = Database()
        tenant.listener().membershipChanged(membership.toString())
        assertFalse(tenant.has("insert into memberships"))
        assertTrue(tenant.has("insert into authorization_event_quarantine"))
        for (event in malformed) {
            val db = Database()
            db.listener().roleChanged(event.toString())
            assertFalse(db.has("insert into roles"))
            assertTrue(db.has("insert into authorization_event_quarantine"))
        }
    }

    @Test
    fun jdbcCleanupFailuresArePersistedWithoutApplyingProjection() {
        for (resource in listOf("claim-result", "claim-select", "claim-statement", "connection")) {
            val db = Database()
            db.closeFailure = resource
            db.storedPayload = "invalid-json"
            assertThrows(GovernedException::class.java) { db.listener().roleChanged(payload()) }
            assertTrue(db.has("returning retry_status"), resource)
            assertFalse(db.has("insert into roles"), resource)
        }
    }

    private class Database {
        val sqls = ArrayList<String>()
        val boundValues = ArrayList<Any?>()
        var topic: String = "identity.role.v1"
        var storedPayload: String? = payload()
        var status: String = "RETRY_PENDING"
        var failureStatus: String = "RETRY_PENDING"
        var failSql: String? = null
        var closeFailure: String? = null
        var runtimeFailure: Boolean = false
        var governedFailure: Boolean = false
        var governedError: ErrorDefinition = ErrorCatalog.EVENT_CORRUPT
        var useSavepoint: Boolean = false
        var failFailureStorage: Boolean = false
        var rowExists: Boolean = true
        var replayEligible: Boolean = true
        var rollbackFailure: Boolean = false
        var replayClaimCount: Int = 1
        var processing: Timestamp? = null
        var nextRetry: Timestamp? = null
        var insertCount: Int = 0
        var resumeCount: Int = 1
        var deadLetterCount: Int = 1
        var attempts: Int = 0
        var attemptIncrement: Int = -1
        var commits: Int = 0
        var retryRows: List<Map<String, Any?>> = emptyList()

        fun has(fragment: String): Boolean = sqls.any { it.contains(fragment) }

        fun listener(): AuthorizationProjectionListener {
            val source = proxy(DataSource::class.java) { method, _ ->
                if (method == "getConnection") connection() else null
            }
            return AuthorizationProjectionListener(
                source,
                MAPPER,
                AuthorizationService(source, "synthetic-test-only")
            )
        }

        fun connection(): Connection {
            return proxy(Connection::class.java) { method, args ->
                when (method) {
                    "prepareStatement" -> statement(args!![0] as String)
                    "close" -> {
                        if (closeFailure == "connection") throw SQLException("synthetic close")
                        null
                    }

                    "commit" -> {
                        commits++
                        null
                    }

                    "setSavepoint" -> if (useSavepoint) proxy(Savepoint::class.java) { _, _ -> null } else null

                    "rollback" -> {
                        if (rollbackFailure) throw SQLException("synthetic rollback")
                        null
                    }

                    else -> null
                }
            }
        }

        fun statement(sql: String): PreparedStatement {
            sqls.add(sql)
            val parameters = HashMap<Int, Any?>()
            return proxy(PreparedStatement::class.java) { method, args ->
                if (method == "close" && (
                        (closeFailure == "claim-statement" &&
                            sql.contains("on conflict (event_id, consumer) do nothing")) ||
                            (closeFailure == "claim-select" &&
                                sql.startsWith("select topic, payload::text, retry_status, next_retry_at"))
                        )
                ) {
                    throw SQLException("synthetic close")
                }
                if (method.startsWith("set")) {
                    parameters[args!![0] as Int] = args[1]
                    boundValues.add(args[1])
                }
                if (method == "executeUpdate" || method == "executeQuery") {
                    if (failSql != null && sql.contains(failSql!!)) {
                        if (governedFailure) throw GovernedException(governedError)
                        if (runtimeFailure) throw IllegalStateException("synthetic failure")
                        throw SQLException("synthetic failure")
                    }
                    if (failFailureStorage && sql.contains("returning retry_status")) {
                        throw SQLException("synthetic")
                    }
                }
                if (method == "executeUpdate") {
                    return@proxy when {
                        sql.contains("on conflict (event_id, consumer) do nothing") -> insertCount
                        sql.contains("attempts=attempts+?") -> {
                            attemptIncrement = parameters[1] as Int
                            resumeCount
                        }

                        sql.contains("attempts=least") -> deadLetterCount
                        sql.contains("and retry_status='DEAD_LETTERED'") -> replayClaimCount
                        else -> 1
                    }
                }
                if (method == "executeQuery") {
                    if (sql.contains("select event_id, topic")) return@proxy result(retryRows)
                    if (sql.contains("returning retry_status")) {
                        return@proxy result(listOf(mapOf("1" to failureStatus)))
                    }
                    val row = HashMap<String, Any?>()
                    row["replay_eligible"] = replayEligible
                    row["topic"] = topic
                    row["payload"] = storedPayload
                    row["retry_status"] = status
                    row["next_retry_at"] = nextRetry
                    row["processing_started_at"] = processing
                    row["attempts"] = attempts
                    row["max_attempts"] = 5
                    return@proxy result(if (rowExists) listOf(row) else emptyList())
                }
                null
            }
        }

        fun result(rows: List<Map<String, Any?>>): ResultSet {
            var index = -1
            return proxy(ResultSet::class.java) { method, args ->
                when {
                    method == "close" && closeFailure == "claim-result" -> throw SQLException("synthetic close")
                    method == "next" -> ++index < rows.size
                    method.startsWith("get") -> rows[index][args!![0].toString()]
                    else -> null
                }
            }
        }
    }

    private fun interface Call {
        fun invoke(method: String, args: Array<Any?>?): Any?
    }

    companion object {
        private val ID = UUID.fromString("00000000-0000-0000-0000-000000000101")
        private val MAPPER = ObjectMapper()

        private fun replay(db: Database) {
            val admin = Authentication.build(
                "synthetic-admin",
                listOf("platform-super-admin"),
                mapOf(
                    "iss" to "https://synthetic-issuer",
                    "mfa_assurance" to "MFA_RECENT",
                    "mfa_assurance_source" to "synthetic-test-only"
                )
            )
            db.listener().replay(ID, admin, "synthetic replay", ID, null)
        }

        private fun payload(): String {
            val event = MAPPER.createObjectNode()
            event.put("specversion", "1.0").put("id", ID.toString()).put("type", "identity.role.changed")
                .put("source", "synthetic").put("time", "2026-01-01T00:00:00Z").put("subject", "role")
                .put("schemaVersion", "v1").put("aggregateId", ID.toString()).put("institutionId", ID.toString())
                .put("actorId", "synthetic").put("correlationId", ID.toString()).put("causationId", ID.toString())
                .put("datacontenttype", "application/json")
            event.putObject("data").put("roleId", ID.toString()).put("name", "synthetic").put("active", false)
            return event.toString()
        }

        private fun <T> proxy(type: Class<T>, call: Call): T {
            return type.cast(
                Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                    val result = call.invoke(method.name, args)
                    if (result != null || !method.returnType.isPrimitive) {
                        result
                    } else {
                        when (method.returnType) {
                            Boolean::class.javaPrimitiveType -> false
                            Int::class.javaPrimitiveType -> 0
                            Long::class.javaPrimitiveType -> 0L
                            else -> null
                        }
                    }
                }
            )
        }
    }
}
