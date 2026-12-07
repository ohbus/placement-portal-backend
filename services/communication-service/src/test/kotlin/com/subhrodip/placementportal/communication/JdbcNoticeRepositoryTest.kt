package com.subhrodip.placementportal.communication

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

internal class JdbcNoticeRepositoryTest {
    @Test
    fun persistsReadsAttemptsAndAuditWithInstitutionScopedQueries() {
        val database = JdbcStub()
        val repository = JdbcNoticeRepository(database.dataSource())
        val notice = notice()
        repository.insert(notice)

        assertEquals(notice.noticeId(), repository.findByIdempotency(INSTITUTION, "key").orElseThrow().noticeId())
        assertEquals(notice.noticeId(), repository.findById(INSTITUTION, notice.noticeId()).orElseThrow().noticeId())
        assertFalse(repository.findById(INSTITUTION, UUID.randomUUID()).isPresent)
        assertFalse(repository.replayRecorded(INSTITUTION, notice.noticeId(), "replay-key"))
        repository.recordReplay(INSTITUTION, notice.noticeId(), "replay-key")
        assertEquals(true, repository.replayRecorded(INSTITUTION, notice.noticeId(), "replay-key"))
        assertEquals(
            NoticeException.Code.IDEMPOTENCY_CONFLICT,
            assertThrows(NoticeException::class.java) {
                repository.recordReplay(INSTITUTION, notice.noticeId(), "replay-key")
            }.code()
        )
        val recipient = notice.recipients().first()
        repository.recordAttempt(notice.noticeId(), recipient.recipientId(), DeliveryState.SENT, 1, "mailpit:1")
        assertEquals(1, database.noticeStateUpdates)
        assertEquals(
            NoticeState.SENT,
            repository.findById(INSTITUTION, notice.noticeId()).orElseThrow().state()
        )
        assertEquals(
            DeliveryState.SENT,
            repository.findById(INSTITUTION, notice.noticeId()).orElseThrow().recipients().first().state()
        )

        val audit = AuditEntry(
            UUID.randomUUID(), INSTITUTION, notice.noticeId(), "operator", "DELIVERY_SENT",
            "SUCCESS", "synthetic", notice.correlationId(), Instant.now(), "", "hash-1"
        )
        repository.appendAudit(audit)
        assertEquals("hash-1", repository.latestIntegrityHash(INSTITUTION))
        repository.appendChainedAudit(
            INSTITUTION, notice.noticeId(), "operator", "NOTICE_VIEWED", "SUCCESS",
            "synthetic", notice.correlationId(), null, Instant.now(), "${notice.noticeId()}|NOTICE_VIEWED|SUCCESS|synthetic"
        )
        assertEquals(1, database.advisoryLocks)
        assertEquals(2, repository.searchAudit(INSTITUTION, 10, 0).size)
        assertEquals("hash-1", repository.searchAudit(INSTITUTION, 10, 0).last().previousIntegrityHash())
    }

    @Test
    fun storageFailuresBecomeGovernedErrors() {
        val database = JdbcStub()
        val repository = JdbcNoticeRepository(database.dataSource())
        database.fail = true
        assertEquals(
            NoticeException.Code.STORAGE_UNAVAILABLE,
            assertThrows(NoticeException::class.java) { repository.findById(INSTITUTION, UUID.randomUUID()) }.code()
        )
        assertEquals(
            NoticeException.Code.STORAGE_UNAVAILABLE,
            assertThrows(NoticeException::class.java) {
                repository.replayRecorded(INSTITUTION, UUID.randomUUID(), "replay-key")
            }.code()
        )
        assertEquals(
            NoticeException.Code.STORAGE_UNAVAILABLE,
            assertThrows(NoticeException::class.java) {
                repository.recordReplay(INSTITUTION, UUID.randomUUID(), "replay-key")
            }.code()
        )
        assertEquals(
            NoticeException.Code.STORAGE_UNAVAILABLE,
            assertThrows(NoticeException::class.java) { repository.insert(notice()) }.code()
        )
        assertEquals(
            NoticeException.Code.STORAGE_UNAVAILABLE,
            assertThrows(NoticeException::class.java) {
                repository.recordAttempt(UUID.randomUUID(), UUID.randomUUID(), DeliveryState.FAILED, 1, null)
            }.code()
        )
        assertEquals(
            NoticeException.Code.STORAGE_UNAVAILABLE,
            assertThrows(NoticeException::class.java) {
                repository.appendAudit(
                    AuditEntry(
                        UUID.randomUUID(), INSTITUTION, UUID.randomUUID(), "operator",
                        "VIEW", "SUCCESS", "synthetic", UUID.randomUUID(), Instant.now(), "", "hash"
                    )
                )
            }.code()
        )
        assertEquals(
            NoticeException.Code.STORAGE_UNAVAILABLE,
            assertThrows(NoticeException::class.java) { repository.latestIntegrityHash(INSTITUTION) }.code()
        )
        assertEquals(
            NoticeException.Code.STORAGE_UNAVAILABLE,
            assertThrows(NoticeException::class.java) { repository.searchAudit(INSTITUTION, 10, 0) }.code()
        )
        assertEquals(
            NoticeException.Code.STORAGE_UNAVAILABLE,
            assertThrows(NoticeException::class.java) {
                repository.appendChainedAudit(
                    INSTITUTION, null, "operator", "VIEW", "SUCCESS", "synthetic",
                    UUID.randomUUID(), null, Instant.now(), "payload"
                )
            }.code()
        )
    }

    @Test
    fun duplicateNoticeInsertIsAnIdempotencyConflict() {
        val database = JdbcStub()
        database.duplicateNotice = true
        val repository = JdbcNoticeRepository(database.dataSource())
        assertEquals(
            NoticeException.Code.IDEMPOTENCY_CONFLICT,
            assertThrows(NoticeException::class.java) { repository.insert(notice()) }.code()
        )
    }

    private companion object {
        val INSTITUTION: UUID = UUID.randomUUID()

        fun notice(): StoredNotice {
            val noticeId = UUID.randomUUID()
            return StoredNotice(
                noticeId, INSTITUTION, "key", "fingerprint", "welcome", 1, "students", "Subject",
                "Body", NoticeState.PENDING, UUID.randomUUID(), "operator", Instant.now(),
                listOf(
                    StoredRecipient(
                        UUID.randomUUID(), "student", NoticeChannel.EMAIL, "student@example.edu",
                        DeliveryState.PENDING, 0, null
                    )
                )
            )
        }

        fun <T> proxy(type: Class<T>, handler: InvocationHandler): T {
            return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
        }

        fun defaultValue(type: Class<*>): Any? {
            if (!type.isPrimitive) return null
            return when (type) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                else -> null
            }
        }
    }

    private class JdbcStub {
        val notices: MutableMap<UUID, MutableMap<String, Any?>> = HashMap()
        val recipients: MutableList<MutableMap<String, Any?>> = ArrayList()
        val hashes: MutableList<String?> = ArrayList()
        val audits: MutableList<MutableMap<String, Any?>> = ArrayList()
        val replays: MutableList<MutableMap<String, Any?>> = ArrayList()
        var fail: Boolean = false
        var duplicateNotice: Boolean = false
        var noticeStateUpdates: Int = 0
        var advisoryLocks: Int = 0

        fun dataSource(): DataSource {
            return proxy(DataSource::class.java) { _, method, _ ->
                if (method.name == "getConnection") connection() else defaultValue(method.returnType)
            }
        }

        private fun connection(): Connection {
            return proxy(Connection::class.java) { _, method, args ->
                when (method.name) {
                    "prepareStatement" -> statement(args[0] as String)
                    "commit", "rollback", "setAutoCommit" -> {
                        if (fail && method.name == "rollback") {
                            throw SQLException("rollback")
                        }
                        null
                    }
                    else -> defaultValue(method.returnType)
                }
            }
        }

        private fun statement(sql: String): PreparedStatement {
            val parameters: MutableMap<Int, Any?> = HashMap()
            return proxy(PreparedStatement::class.java) { _, method, args ->
                if (fail && (method.name == "executeQuery" || method.name == "executeUpdate" || method.name == "executeBatch")) {
                    throw SQLException("database")
                }
                if (method.name.startsWith("set") && args != null && args.size > 1) {
                    parameters[args[0] as Int] = args[1]
                    return@proxy null
                }
                when (method.name) {
                    "executeQuery" -> resultSet(query(sql, parameters))
                    "executeUpdate" -> update(sql, parameters)
                    "executeBatch" -> intArrayOf(update(sql, parameters))
                    "addBatch" -> null
                    else -> defaultValue(method.returnType)
                }
            }
        }

        private fun query(sql: String, parameters: Map<Int, Any?>): List<Map<String, Any?>> {
            if (sql.startsWith("select pg_advisory_xact_lock")) {
                advisoryLocks++
                return listOf(mapOf("pg_advisory_xact_lock" to null))
            }
            if (sql.startsWith("select integrity_hash")) {
                return if (hashes.isEmpty()) emptyList() else listOf(mapOf("integrity_hash" to hashes.last()))
            }
            if (sql.contains("from notice_audit")) {
                val institution = parameters[1] as UUID
                return audits.filter { row -> row["institution_id"] == institution }
            }
            if (sql.contains("notice_replays")) {
                val institution = parameters[1] as UUID
                val noticeId = parameters[2] as UUID
                val key = parameters[3] as String
                return replays.filter { row ->
                    row["institution_id"] == institution &&
                        row["notice_id"] == noticeId &&
                        row["idempotency_key"] == key
                }
            }
            if (sql.contains("notice_recipients")) {
                val noticeId = parameters[1] as UUID
                return recipients.filter { row -> row["notice_id"] == noticeId }
            }
            val institution = parameters[1] as UUID
            val value = parameters[2]
            return notices.values.filter { row ->
                row["institution_id"] == institution &&
                    if (sql.contains("idempotency_key")) row["idempotency_key"] == value else row["notice_id"] == value
            }
        }

        private fun update(sql: String, parameters: Map<Int, Any?>): Int {
            when {
                sql.startsWith("insert into notices") -> {
                    if (duplicateNotice) {
                        throw SQLException("duplicate", "23505")
                    }
                    val row: MutableMap<String, Any?> = HashMap()
                    row["notice_id"] = parameters[1]
                    row["institution_id"] = parameters[2]
                    row["idempotency_key"] = parameters[3]
                    row["fingerprint"] = parameters[4]
                    row["template_name"] = parameters[5]
                    row["template_version"] = parameters[6]
                    row["audience"] = parameters[7]
                    row["subject"] = parameters[8]
                    row["body"] = parameters[9]
                    row["state"] = parameters[10]
                    row["correlation_id"] = parameters[11]
                    row["traceparent"] = parameters[12]
                    row["actor_reference"] = parameters[13]
                    row["created_at"] = parameters[14]
                    notices[parameters[1] as UUID] = row
                }
                sql.startsWith("insert into notice_recipients") -> {
                    val row: MutableMap<String, Any?> = HashMap()
                    row["recipient_id"] = parameters[1]
                    row["notice_id"] = parameters[2]
                    row["institution_id"] = parameters[3]
                    row["subject_reference"] = parameters[4]
                    row["channel"] = parameters[5]
                    row["destination"] = parameters[6]
                    row["state"] = parameters[7]
                    row["attempts"] = parameters[8]
                    recipients.add(row)
                }
                sql.startsWith("insert into delivery_attempts") -> return 1
                sql.startsWith("update notice_recipients") -> {
                    val noticeId = parameters[4] as UUID
                    val recipientId = parameters[5] as UUID
                    recipients.filter { row -> row["notice_id"] == noticeId && row["recipient_id"] == recipientId }
                        .forEach { row ->
                            row["state"] = parameters[1]
                            row["attempts"] = parameters[2]
                            row["external_reference"] = parameters[3]
                        }
                }
                sql.startsWith("update notices set state") -> {
                    noticeStateUpdates++
                    val noticeId = parameters[4] as UUID
                    val noticeRecipients = recipients.filter { row -> row["notice_id"] == noticeId }
                    val newState = when {
                        noticeRecipients.any { it["state"] == "DLQ" } -> "DLQ"
                        noticeRecipients.any { it["state"] == "FAILED" } -> "PARTIAL"
                        noticeRecipients.all { it["state"] == "SENT" } -> "SENT"
                        else -> "PENDING"
                    }
                    notices[noticeId]?.put("state", newState)
                }
                sql.startsWith("insert into notice_audit") -> {
                    hashes.add(parameters[12] as String?)
                    val row: MutableMap<String, Any?> = HashMap()
                    row["event_id"] = parameters[1]
                    row["notice_id"] = parameters[2]
                    row["institution_id"] = parameters[3]
                    row["actor_reference"] = parameters[4]
                    row["action"] = parameters[5]
                    row["outcome"] = parameters[6]
                    row["reason"] = parameters[7]
                    row["correlation_id"] = parameters[8]
                    row["traceparent"] = parameters[9]
                    row["occurred_at"] = parameters[10]
                    row["previous_integrity_hash"] = parameters[11]
                    row["integrity_hash"] = parameters[12]
                    audits.add(row)
                }
                sql.startsWith("insert into notice_replays") -> {
                    val row: MutableMap<String, Any?> = HashMap()
                    row["institution_id"] = parameters[1]
                    row["notice_id"] = parameters[2]
                    row["idempotency_key"] = parameters[3]
                    if (replays.any { existing -> existing == row }) {
                        throw SQLException("duplicate", "23505")
                    }
                    replays.add(row)
                }
            }
            return 1
        }

        private fun resultSet(rows: List<Map<String, Any?>>): ResultSet {
            return proxy(ResultSet::class.java, ResultHandler(rows))
        }
    }

    private class ResultHandler(private val rows: List<Map<String, Any?>>) : InvocationHandler {
        private var index = -1

        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            if (method.name == "next") return ++index < rows.size
            if (method.name == "close") return null
            if (index < 0 || index >= rows.size) return defaultValue(method.returnType)
            val arg0 = args?.get(0)
            val value = if (arg0 is Int && arg0 == 1) {
                rows[index].values.first()
            } else {
                rows[index][arg0 as String]
            }
            if (method.name == "getInt") return (value as Number).toInt()
            if (method.name == "getTimestamp" && value is Instant) {
                return Timestamp.from(value)
            }
            if (method.name == "getObject" && args != null && args.size == 2) return value
            return value
        }
    }
}
