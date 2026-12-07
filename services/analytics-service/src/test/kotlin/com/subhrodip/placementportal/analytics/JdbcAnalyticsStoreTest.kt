package com.subhrodip.placementportal.analytics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Statement
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

internal class JdbcAnalyticsStoreTest {
    @Test
    fun persistsClaimsEffectsQuarantineAndRebuildDeletes() {
        val database = FakeDatabase()
        val store = JdbcAnalyticsStore(database.dataSource())
        val event = ProjectionEvent(
            UUID.randomUUID(),
            "student.enrolled",
            INSTITUTION,
            EVENT_TIME,
            UUID.randomUUID(),
            mapOf("aggregateId" to "synthetic"),
        )
        assertTrue(store.claim(event))
        database.claimUpdateCount = 0
        assertTrue(!store.claim(event))
        store.apply(INSTITUTION, "enrolment-total", BigDecimal.ONE, event)
        store.quarantine(event, "replay-test")
        assertTrue(store.claimReplay(event))
        store.apply(INSTITUTION, "enrolment-total", BigDecimal.ONE, event)
        assertEquals(BigDecimal.ONE, store.read(INSTITUTION, "enrolment-total", EVENT_TIME).value)
        database.hasRow = false
        assertEquals(BigDecimal.ZERO, store.read(INSTITUTION, "enrolment-total", EVENT_TIME).value)
    }

    @Test
    fun readsNeverWhenProjectionHasNoRow() {
        val database = FakeDatabase()
        database.hasRow = false
        val store = JdbcAnalyticsStore(database.dataSource())
        assertEquals("NEVER", store.read(INSTITUTION, "enrolment-total", EVENT_TIME).freshness)
    }

    @Test
    fun handlesProjectionWithNullEventTime() {
        val database = FakeDatabase()
        database.nullTimestamp = true
        val store = JdbcAnalyticsStore(database.dataSource())
        assertEquals("NEVER", store.read(INSTITUTION, "enrolment-total", EVENT_TIME).freshness)
    }

    @Test
    fun translatesDatabaseFailuresAndExpiredClaims() {
        val database = FakeDatabase()
        database.failUpdates = true
        val store = JdbcAnalyticsStore(database.dataSource())
        val event = ProjectionEvent(
            UUID.randomUUID(),
            "student.enrolled",
            INSTITUTION,
            EVENT_TIME,
            UUID.randomUUID(),
            emptyMap(),
        )
        assertThrows(AnalyticsException::class.java) { store.claim(event) }
        val invalidJson = ProjectionEvent(
            UUID.randomUUID(),
            "student.enrolled",
            INSTITUTION,
            EVENT_TIME,
            UUID.randomUUID(),
            mapOf("aggregateId" to Any()),
        )
        assertThrows(AnalyticsException::class.java) { store.claim(invalidJson) }
        assertThrows(AnalyticsException::class.java) {
            store.apply(INSTITUTION, "enrolment-total", BigDecimal.ONE, event)
        }
        assertThrows(AnalyticsException::class.java) { store.quarantine(event, "failure") }
        assertThrows(AnalyticsException::class.java) { store.claimReplay(event) }
        assertThrows(AnalyticsException::class.java) { store.acknowledge(event) }
        assertThrows(AnalyticsException::class.java) { store.rebuild(INSTITUTION, emptyList()) }
        assertThrows(AnalyticsException::class.java) {
            store.operation("REBUILD", INSTITUTION, null, SCOPE, "RUNNING")
        }

        val expired = FakeDatabase()
        expired.processedUpdateCount = 0
        val expiredStore = JdbcAnalyticsStore(expired.dataSource())
        assertThrows(AnalyticsException::class.java) {
            expiredStore.apply(INSTITUTION, "enrolment-total", BigDecimal.ONE, event)
        }
    }

    @Test
    fun translatesQueryFailure() {
        val database = FakeDatabase()
        database.failQueries = true
        val store = JdbcAnalyticsStore(database.dataSource())
        assertThrows(AnalyticsException::class.java) { store.read(INSTITUTION, "enrolment-total", EVENT_TIME) }
    }

    @Test
    fun recordsOperationAndRollsBackRebuildAndAcknowledgementFailures() {
        val database = FakeDatabase()
        val store = JdbcAnalyticsStore(database.dataSource())
        val event = ProjectionEvent(
            UUID.randomUUID(),
            "student.enrolled",
            INSTITUTION,
            EVENT_TIME,
            UUID.randomUUID(),
            emptyMap(),
        )
        store.operation("REBUILD", INSTITUTION, null, SCOPE, "RUNNING")
        store.operation("REPLAY", INSTITUTION, event, SCOPE, "DUPLICATE")
        store.acknowledge(event)
        store.rebuild(INSTITUTION, listOf(AnalyticsStore.ProjectionEffect(event, "enrolment-total", BigDecimal.ONE)))
        store.rebuild(INSTITUTION, listOf(AnalyticsStore.ProjectionEffect(event, null, null)))
        database.claimUpdateCount = 0
        assertThrows(AnalyticsException::class.java) {
            store.rebuild(INSTITUTION, listOf(AnalyticsStore.ProjectionEffect(event, "enrolment-total", BigDecimal.ONE)))
        }
        database.processedUpdateCount = 0
        assertThrows(AnalyticsException::class.java) { store.acknowledge(event) }
        assertTrue(database.rollbacks >= 2)
    }

    @Test
    fun atomicallyQuarantinesAndAuditsScopedEvents() {
        val database = FakeDatabase()
        val store = JdbcAnalyticsStore(database.dataSource())
        val event = ProjectionEvent(
            UUID.randomUUID(),
            "unknown.event",
            INSTITUTION,
            EVENT_TIME,
            UUID.randomUUID(),
            emptyMap(),
        )
        store.quarantineAndAudit(event, "UNKNOWN_EVENT_TYPE", SCOPE)
        assertTrue(database.statements.any { it.startsWith("insert into analytics_dlq") })
        assertTrue(database.statements.any { it.startsWith("insert into analytics_operation_audit") })
        store.quarantineAndAudit(event, "UNKNOWN_EVENT_TYPE", null)

        database.failUpdates = true
        assertThrows(AnalyticsException::class.java) {
            store.quarantineAndAudit(event, "UNKNOWN_EVENT_TYPE", SCOPE)
        }
        assertTrue(database.rollbacks > 0)
    }

    @Test
    fun coversAcceptErrorMessagesRebuildAggregationAndAcknowledgeAudit() {
        val database = FakeDatabase()
        val store = JdbcAnalyticsStore(database.dataSource())
        val first = ProjectionEvent(
            UUID.randomUUID(),
            "student.enrolled",
            INSTITUTION,
            EVENT_TIME,
            UUID.randomUUID(),
            emptyMap(),
        )
        val later = ProjectionEvent(
            UUID.randomUUID(),
            "student.enrolled",
            INSTITUTION,
            EVENT_TIME.plusSeconds(10),
            UUID.randomUUID(),
            emptyMap(),
        )
        val earlier = ProjectionEvent(
            UUID.randomUUID(),
            "student.enrolled",
            INSTITUTION,
            EVENT_TIME.minusSeconds(10),
            UUID.randomUUID(),
            emptyMap(),
        )

        store.acknowledgeAndAudit(first, SCOPE)
        database.claimUpdateCount = Statement.SUCCESS_NO_INFO
        store.rebuild(
            INSTITUTION,
            listOf(
                AnalyticsStore.ProjectionEffect(first, "enrolment-total", BigDecimal.ONE),
                AnalyticsStore.ProjectionEffect(later, "enrolment-total", BigDecimal.ONE),
                AnalyticsStore.ProjectionEffect(earlier, "enrolment-total", BigDecimal.ONE),
            ),
        )

        database.failUpdates = true
        val quarantineFailure = assertThrows(AnalyticsException::class.java) {
            store.accept(first, null, null, false, SCOPE)
        }
        assertEquals("analytics quarantine unavailable", quarantineFailure.message)
        val noopFailure = assertThrows(AnalyticsException::class.java) {
            store.accept(first, null, null, true, SCOPE)
        }
        assertEquals("analytics storage unavailable", noopFailure.message)
        val unscopedFailure = assertThrows(AnalyticsException::class.java) {
            store.accept(first, null, null, false, null)
        }
        assertEquals("analytics storage unavailable", unscopedFailure.message)
        val kpiFailure = assertThrows(AnalyticsException::class.java) {
            store.accept(first, "enrolment-total", BigDecimal.ONE, false, SCOPE)
        }
        assertEquals("analytics storage unavailable", kpiFailure.message)
    }

    private class FakeDatabase {
        val statements = mutableListOf<String>()
        var rollbacks = 0
        var hasRow = true
        var failUpdates = false
        var failQueries = false
        var processedUpdateCount = 1
        var claimUpdateCount = 1
        var nullTimestamp = false

        fun dataSource(): DataSource =
            proxy(
                DataSource::class.java,
                InvocationHandler { _, method, _ ->
                    if (method.name == "getConnection") {
                        connection()
                    } else {
                        defaultValue(method.returnType)
                    }
                },
            )

        private fun connection(): Connection =
            proxy(
                Connection::class.java,
                InvocationHandler { _, method, args ->
                    if (method.name == "rollback") {
                        rollbacks++
                    }
                    if (method.name == "prepareStatement") {
                        statement(if (args.isNullOrEmpty()) "" else args[0].toString())
                    } else {
                        defaultValue(method.returnType)
                    }
                },
            )

        private fun statement(sql: String): PreparedStatement {
            statements.add(sql)
            var batchSize = 0
            return proxy(
                PreparedStatement::class.java,
                InvocationHandler { _, method, _ ->
                    if (method.name == "addBatch") {
                        batchSize++
                        return@InvocationHandler null
                    }
                    if (method.name == "executeBatch") {
                        if (failUpdates) {
                            throw SQLException("synthetic database outage")
                        }
                        val count = if (sql.startsWith("insert into analytics_events")) claimUpdateCount else 1
                        return@InvocationHandler IntArray(batchSize) { count }
                    }
                    if (method.name == "executeUpdate") {
                        if (failUpdates) {
                            throw SQLException("synthetic database outage")
                        }
                        if (sql.startsWith("insert into analytics_events")) {
                            return@InvocationHandler claimUpdateCount
                        }
                        return@InvocationHandler if (sql.startsWith("update analytics_events set processed")) processedUpdateCount else 1
                    }
                    if (method.name == "executeQuery") {
                        if (failQueries) {
                            throw SQLException("synthetic database outage")
                        }
                        if (sql.startsWith("select event_id from analytics_events")) {
                            return@InvocationHandler proxy(
                                ResultSet::class.java,
                                InvocationHandler { _, operation, _ -> defaultValue(operation.returnType) },
                            )
                        }
                        return@InvocationHandler resultSet()
                    }
                    defaultValue(method.returnType)
                },
            )
        }

        private fun resultSet(): ResultSet =
            proxy(
                ResultSet::class.java,
                object : InvocationHandler {
                    private var first = true

                    override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
                        if (method.name == "next") {
                            if (!hasRow || !first) {
                                return false
                            }
                            first = false
                            return true
                        }
                        if (method.name == "getBigDecimal") {
                            return BigDecimal.ONE
                        }
                        if (method.name == "getTimestamp") {
                            return if (nullTimestamp) null else Timestamp.from(EVENT_TIME)
                        }
                        if (method.name == "getObject") {
                            return UUID.randomUUID()
                        }
                        return defaultValue(method.returnType)
                    }
                },
            )
    }

    private companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101")
        private val SCOPE = AnalyticsScope(
            "synthetic-issuer",
            "synthetic-provider",
            null,
            true,
            "MFA_RECENT",
            "synthetic-source",
            "synthetic recovery",
            setOf("platform-super-admin"),
        )
        private val EVENT_TIME = Instant.parse("2026-01-01T00:00:00Z")

        @Suppress("UNCHECKED_CAST")
        private fun <T> proxy(type: Class<T>, handler: InvocationHandler): T =
            Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler) as T

        private fun defaultValue(type: Class<*>): Any? {
            if (!type.isPrimitive) return null
            return when (type) {
                Boolean::class.javaPrimitiveType -> false
                Byte::class.javaPrimitiveType -> 0.toByte()
                Short::class.javaPrimitiveType -> 0.toShort()
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0F
                Double::class.javaPrimitiveType -> 0.0
                Char::class.javaPrimitiveType -> '\u0000'
                else -> null
            }
        }
    }
}
