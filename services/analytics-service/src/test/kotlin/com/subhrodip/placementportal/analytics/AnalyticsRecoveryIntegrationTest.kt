package com.subhrodip.placementportal.analytics

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.containers.PostgreSQLContainer
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.SQLException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource

internal class AnalyticsRecoveryIntegrationTest {
    @Test
    fun preservesCanonicalHistoryAndRetryabilityAcrossRebuildAndReplayFailures() {
        PostgreSQLContainer("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).load().migrate()
            val dataSource = PGSimpleDataSource().apply {
                setUrl(postgres.jdbcUrl)
                user = postgres.username
                password = postgres.password
            }
            val store = JdbcAnalyticsStore(dataSource)
            val service = AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC))
            val scope = AnalyticsScope(
                "synthetic-issuer",
                "synthetic-provider",
                null,
                true,
                "MFA_RECENT",
                "synthetic-source",
                "synthetic recovery",
                setOf("platform-super-admin"),
            )
            store.operation("REBUILD", INSTITUTION, null, scope, "RUNNING")
            store.operation("REBUILD", INSTITUTION, null, scope, "RUNNING")
            assertEquals("RUNNING", store.read(INSTITUTION, "enrolment-total", NOW).rebuildState)
            store.operation("REBUILD", INSTITUTION, null, scope, "SUCCEEDED")
            assertEquals("SUCCEEDED", store.read(INSTITUTION, "enrolment-total", NOW).rebuildState)
            val enrolled = event("student.enrolled", emptyMap())
            val noop = event("attendance.marked", mapOf("shortage" to false))
            assertEquals("APPLIED", service.accept(enrolled).outcome)
            assertEquals("ACKNOWLEDGED", service.accept(noop).outcome)
            assertEquals("DUPLICATE", service.accept(noop).outcome)
            assertEquals(0L, service.query("enrolment-total", INSTITUTION, scope).lagSeconds)

            service.rebuild(INSTITUTION, scope, listOf(enrolled, noop))
            assertEquals("SUCCEEDED", service.query("enrolment-total", INSTITUTION, scope).rebuildState)
            assertEquals("DUPLICATE", service.accept(enrolled).outcome)
            assertThrows(AnalyticsException::class.java) { service.rebuild(INSTITUTION, scope, listOf(enrolled)) }
            assertEquals("FAILED", service.query("enrolment-total", INSTITUTION, scope).rebuildState)
            assertEquals(0, BigDecimal.ONE.compareTo(service.query("enrolment-total", INSTITUTION, scope).value))

            val overflow = event(
                "finance.payment.updated",
                mapOf("status" to "SUCCEEDED", "amount" to "999999999999999999999999"),
            )
            assertThrows(AnalyticsException::class.java) {
                service.rebuild(INSTITUTION, scope, listOf(enrolled, noop, overflow))
            }
            assertEquals(0, BigDecimal.ONE.compareTo(service.query("enrolment-total", INSTITUTION, scope).value))
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("select count(*) from analytics_events").use { rows ->
                        assertTrue(rows.next())
                        assertEquals(2, rows.getInt(1))
                    }
                }
            }

            val poison = event("finance.payment.updated", mapOf("status" to "SUCCEEDED", "amount" to "bad"))
            assertEquals("QUARANTINED", service.accept(poison).outcome)
            val corrected = ProjectionEvent(
                poison.eventId,
                poison.type,
                INSTITUTION,
                NOW,
                poison.correlationId,
                mapOf("status" to "SUCCEEDED", "amount" to "999999999999999999999999"),
            )
            assertThrows(AnalyticsException::class.java) { service.replay(corrected, scope) }
            val repaired = ProjectionEvent(
                poison.eventId,
                poison.type,
                INSTITUTION,
                NOW,
                poison.correlationId,
                mapOf("status" to "SUCCEEDED", "amount" to "12.50"),
            )
            assertEquals("APPLIED", service.replay(repaired, scope).outcome)
            assertEquals("DUPLICATE", service.replay(repaired, scope).outcome)
            assertEquals(
                0,
                BigDecimal("12.50").compareTo(service.query("fees-demanded-collected-outstanding", INSTITUTION, scope).value),
            )
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    assertThrows(SQLException::class.java) {
                        statement.executeUpdate("delete from analytics_operation_audit")
                    }
                    statement.executeQuery(
                        "select count(*) from analytics_operation_audit where operation = 'REPLAY' and correlation_id is not null",
                    ).use { rows ->
                        assertTrue(rows.next())
                        assertEquals(6, rows.getInt(1))
                    }
                }
            }
        }
    }

    @Test
    fun concurrentAcceptClaimsAndAppliesEventExactlyOnce() {
        PostgreSQLContainer("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).load().migrate()
            val dataSource = PGSimpleDataSource().apply {
                setUrl(postgres.jdbcUrl)
                user = postgres.username
                password = postgres.password
            }
            val store = JdbcAnalyticsStore(dataSource)
            val service = AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC))
            val sharedEvent = event("student.enrolled", emptyMap())
            val ready = CountDownLatch(2)
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val futures = List(2) {
                    pool.submit<String> {
                        ready.countDown()
                        assertTrue(start.await(5, TimeUnit.SECONDS))
                        service.accept(sharedEvent).outcome
                    }
                }
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                start.countDown()
                val outcomes = futures.map { it.get(10, TimeUnit.SECONDS) }.sorted()
                assertEquals(listOf("APPLIED", "DUPLICATE"), outcomes)
                assertEquals(
                    0,
                    BigDecimal.ONE.compareTo(store.read(INSTITUTION, "enrolment-total", NOW).value),
                )
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun retriesClaimedEventAfterTransientApplyFailureWithoutDroppingAsDuplicate() {
        PostgreSQLContainer("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).load().migrate()
            val delegate = PGSimpleDataSource().apply {
                setUrl(postgres.jdbcUrl)
                user = postgres.username
                password = postgres.password
            }
            val failNextApply = AtomicBoolean(true)
            val flakyDataSource = Proxy.newProxyInstance(
                DataSource::class.java.classLoader,
                arrayOf(DataSource::class.java),
            ) { _, method, args ->
                if (method.name == "getConnection") {
                    val connection = (method.invoke(delegate, *(args ?: emptyArray())) as Connection)
                    Proxy.newProxyInstance(
                        Connection::class.java.classLoader,
                        arrayOf(Connection::class.java),
                    ) { _, connMethod, connArgs ->
                        if (connMethod.name == "prepareStatement" &&
                            connArgs?.firstOrNull()?.toString()?.startsWith("insert into analytics_kpis") == true
                        ) {
                            val statement = connMethod.invoke(connection, *connArgs) as PreparedStatement
                            Proxy.newProxyInstance(
                                PreparedStatement::class.java.classLoader,
                                arrayOf(PreparedStatement::class.java),
                            ) { _, stmtMethod, stmtArgs ->
                                if (stmtMethod.name == "executeUpdate" && failNextApply.compareAndSet(true, false)) {
                                    throw SQLException("synthetic transient apply failure")
                                }
                                stmtMethod.invoke(statement, *(stmtArgs ?: emptyArray()))
                            }
                        } else {
                            connMethod.invoke(connection, *(connArgs ?: emptyArray()))
                        }
                    }
                } else {
                    method.invoke(delegate, *(args ?: emptyArray()))
                }
            } as DataSource

            val store = JdbcAnalyticsStore(flakyDataSource)
            val enrolled = event("student.enrolled", emptyMap())
            assertThrows(AnalyticsException::class.java) {
                store.accept(enrolled, "enrolment-total", BigDecimal.ONE, false, null)
            }
            assertEquals("APPLIED", store.accept(enrolled, "enrolment-total", BigDecimal.ONE, false, null))
            assertEquals("DUPLICATE", store.accept(enrolled, "enrolment-total", BigDecimal.ONE, false, null))
            assertEquals(0, BigDecimal.ONE.compareTo(store.read(INSTITUTION, "enrolment-total", NOW).value))
        }
    }

    private companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101")
        private val NOW = Instant.parse("2026-01-01T00:00:00Z")

        private fun event(type: String, data: Map<String, Any>): ProjectionEvent =
            ProjectionEvent(UUID.randomUUID(), type, INSTITUTION, NOW, UUID.randomUUID(), data)
    }
}
