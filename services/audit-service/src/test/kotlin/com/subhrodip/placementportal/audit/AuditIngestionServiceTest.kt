package com.subhrodip.placementportal.audit

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.containers.PostgreSQLContainer
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.sql.DataSource

internal class AuditIngestionServiceTest {
    @Test
    fun recoversAfterStorageUnavailableAndServiceRestart() {
        PostgreSQLContainer("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).load().migrate()
            val delegate = PGSimpleDataSource().apply {
                setUrl(postgres.jdbcUrl)
                user = postgres.username
                password = postgres.password
            }
            val unavailable = AtomicBoolean(true)
            val recovering = recoveringDataSource(delegate, unavailable)
            val institution = UUID.randomUUID()
            val event = event(UUID.randomUUID(), institution, "notice-delivered", "subject-opaque")

            val beforeRestart = AuditIngestionService(recovering)
            assertThrows(AuditIngestionService.AuditIngestionException::class.java) { beforeRestart.ingest(event) }

            unavailable.set(false)
            val afterRestart = AuditIngestionService(recovering)
            assertEquals(AuditIngestionService.IngestStatus.ACCEPTED, afterRestart.ingest(event).status)
            assertEquals(AuditIngestionService.IngestStatus.DUPLICATE, afterRestart.ingest(event).status)
            val recovered = event(UUID.randomUUID(), institution, "notice-replayed", "subject-opaque")
            assertEquals(AuditIngestionService.IngestStatus.ACCEPTED, afterRestart.ingest(recovered).status)
            assertTrue(afterRestart.verifyIntegrity(institution))
            assertEquals(2, afterRestart.search(institution, null, 10).size)
        }
    }

    @Test
    fun deduplicatesAndChainsEventsWithoutPersistingRawIdentity() {
        PostgreSQLContainer("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).load().migrate()
            val dataSource = PGSimpleDataSource().apply {
                setUrl(postgres.jdbcUrl)
                user = postgres.username
                password = postgres.password
            }
            val service = AuditIngestionService(dataSource)
            val institution = UUID.randomUUID()
            val eventId = UUID.randomUUID()
            val event = event(eventId, institution, "registration", "student-opaque")

            assertEquals(AuditIngestionService.IngestStatus.ACCEPTED, service.ingest(event).status)
            assertEquals(AuditIngestionService.IngestStatus.DUPLICATE, service.ingest(event).status)
            assertTrue(service.verifyIntegrity(institution))
            assertEquals(1, service.search(institution, "registration", 10).size)
            assertEquals(0, service.search(UUID.randomUUID(), null, 10).size)

            val second = event(UUID.randomUUID(), institution, "attendance-correction", "student-two")
            service.ingest(second)
            assertTrue(service.verifyIntegrity(institution))
            assertEquals(2, service.search(institution, null, 10).size)
            assertEquals(2, service.searchGlobal(null, null, null, null, null, null, 10).size)
            assertEquals(1, service.searchGlobal(null, null, "registration", null, null, null, 10).size)
            assertThrows(IllegalArgumentException::class.java) {
                service.searchGlobal(null, null, null, null, Instant.now(), Instant.now().minusSeconds(1), 10)
            }
            val stored = service.search(
                institution,
                null,
                null,
                "attendance-correction",
                "SUCCESS",
                Instant.now().minusSeconds(60),
                Instant.now().plusSeconds(60),
                10,
            ).first()
            assertEquals("attendance-correction", stored.action)
            assertEquals(1, service.search(institution, stored.actorId, stored.targetId, null, "SUCCESS", null, null, 10).size)
            assertEquals(
                1,
                service.search(institution, stored.actorId, stored.targetId, null, "SUCCESS", null, null, stored.correlationId, null, 10).size,
            )
            val cursor = AuditIngestionService.cursor(stored)
            assertEquals(1, service.search(institution, null, null, null, null, null, null, null, cursor, 10).size)
            assertEquals(1, service.searchGlobal(null, null, null, null, null, null, stored.correlationId, null, 10).size)
            assertThrows(IllegalArgumentException::class.java) {
                service.searchGlobal(null, null, null, null, null, null, null, "invalid", 10)
            }
            assertThrows(IllegalArgumentException::class.java) {
                service.search(institution, null, null, null, null, Instant.now(), Instant.now().minusSeconds(1), 10)
            }
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select actor_id_hash, previous_integrity_hash, integrity_hash from audit_events order by occurred_at, event_id",
                ).use { statement ->
                    statement.executeQuery().use { rows ->
                        assertTrue(rows.next())
                        val firstHash = rows.getString("integrity_hash")
                        assertTrue(!rows.getString("actor_id_hash").contains("student-opaque"))
                        assertTrue(rows.next())
                        assertEquals(firstHash, rows.getString("previous_integrity_hash"))
                    }
                }
            }
            dataSource.connection.use { connection ->
                connection.prepareStatement("alter table audit_events disable trigger audit_events_append_only").use { statement ->
                    statement.executeUpdate()
                }
            }
            dataSource.connection.use { connection ->
                connection.prepareStatement("update audit_events set previous_integrity_hash = 'tampered' where event_id = ?").use { statement ->
                    statement.setObject(1, eventId)
                    statement.executeUpdate()
                }
            }
            dataSource.connection.use { connection ->
                connection.prepareStatement("alter table audit_events enable trigger audit_events_append_only").use { statement ->
                    statement.executeUpdate()
                }
            }
            assertEquals(false, service.verifyIntegrity(institution))
        }
    }

    @Test
    fun rejectsConflictingIdentityAndAppendOnlyMutation() {
        PostgreSQLContainer("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).load().migrate()
            val dataSource = PGSimpleDataSource().apply {
                setUrl(postgres.jdbcUrl)
                user = postgres.username
                password = postgres.password
            }
            val service = AuditIngestionService(dataSource)
            val institution = UUID.randomUUID()
            val eventId = UUID.randomUUID()
            service.ingest(event(eventId, institution, "payment", "student-one"))
            assertThrows(AuditIngestionService.AuditIngestionException::class.java) {
                service.ingest(event(eventId, institution, "payment", "student-two"))
            }
            assertThrows(Exception::class.java) {
                dataSource.connection.use { connection ->
                    connection.prepareStatement("update audit_events set outcome = 'DENIED' where event_id = ?").use { statement ->
                        statement.setObject(1, eventId)
                        statement.executeUpdate()
                    }
                }
            }
            assertThrows(IllegalArgumentException::class.java) {
                service.ingest(event(UUID.randomUUID(), institution, "payment", "student@example.test"))
            }
        }
    }

    @Test
    fun retentionWorkerRecordsHeldEvidenceWithoutDeletingAuditRows() {
        PostgreSQLContainer("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).load().migrate()
            val dataSource = PGSimpleDataSource().apply {
                setUrl(postgres.jdbcUrl)
                user = postgres.username
                password = postgres.password
            }
            val institution = UUID.randomUUID()
            val target = UUID.randomUUID()
            val hold = UUID.randomUUID()
            val ingestion = AuditIngestionService(dataSource)
            ingestion.ingest(event(UUID.randomUUID(), institution, "erasure", target, Instant.now().minus(Duration.ofDays(365))))
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    """
                    insert into privacy_holds(hold_id, institution_id, subject_ref, reason, status, applied_by, applied_at)
                    values (?, ?, ?, 'synthetic legal hold', 'ACTIVE', 'retention-test', now())
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, hold)
                    statement.setObject(2, institution)
                    statement.setString(3, target.toString())
                    statement.executeUpdate()
                }
            }
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    """
                    select count(h.hold_id) from audit_events e left join privacy_holds h
                    on h.institution_id = e.institution_id and h.subject_ref = e.target_id::text and h.status = 'ACTIVE'
                    where e.institution_id = ? and e.target_id = ? and e.occurred_at <= ?
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, institution)
                    statement.setObject(2, target)
                    statement.setTimestamp(3, Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")))
                    statement.executeQuery().use { rows ->
                        assertTrue(rows.next())
                        assertEquals(1, rows.getInt(1))
                    }
                }
            }
            val retention = AuditRetentionService(
                dataSource,
                Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC),
            )
            assertThrows(IllegalArgumentException::class.java) {
                retention.evaluate(null, Instant.parse("2026-01-01T00:00:00Z"), 100)
            }
            assertThrows(IllegalArgumentException::class.java) {
                retention.evaluate(institution, null, 100)
            }
            assertThrows(IllegalArgumentException::class.java) {
                retention.evaluate(institution, Instant.parse("2026-01-01T00:00:00Z"), 0)
            }
            assertEquals(1, retention.evaluate(institution, Instant.parse("2026-01-01T00:00:00Z"), 100))
            assertEquals(0, retention.evaluate(institution, Instant.parse("2026-01-01T00:00:00Z"), 100))
            retention.scheduledSweep()
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    """
                    select d.decision, d.hold_id, count(e.event_id)
                    from audit_retention_decisions d
                    join audit_events e on e.event_id = d.event_id
                    where d.institution_id = ?
                    group by d.decision, d.hold_id
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, institution)
                    statement.executeQuery().use { rows ->
                        assertTrue(rows.next())
                        assertEquals("RETAIN_HELD", rows.getString(1))
                        assertEquals(hold, rows.getObject(2, UUID::class.java))
                        assertEquals(1L, rows.getLong(3))
                    }
                }
            }
            val secondInstitution = UUID.randomUUID()
            ingestion.ingest(
                AuditIngestionService.AuditEvent(
                    UUID.randomUUID(),
                    "actor-2",
                    secondInstitution,
                    "export",
                    UUID.randomUUID(),
                    "SUCCESS",
                    Instant.parse("2025-01-01T00:00:00Z"),
                    UUID.randomUUID(),
                    null,
                    "standard",
                ),
            )
            ingestion.ingest(
                AuditIngestionService.AuditEvent(
                    UUID.randomUUID(),
                    "actor-2",
                    secondInstitution,
                    "export",
                    UUID.randomUUID(),
                    "SUCCESS",
                    Instant.parse("2025-01-02T00:00:00Z"),
                    UUID.randomUUID(),
                    null,
                    "standard",
                ),
            )
            assertEquals(1, retention.evaluate(secondInstitution, Instant.parse("2026-01-01T00:00:00Z"), 1))
            assertEquals(1, retention.evaluate(secondInstitution, Instant.parse("2026-01-01T00:00:00Z"), 1))
            assertEquals(0, retention.evaluate(secondInstitution, Instant.parse("2026-01-01T00:00:00Z"), 1))
            ingestion.ingest(
                AuditIngestionService.AuditEvent(
                    UUID.randomUUID(),
                    "actor-2",
                    secondInstitution,
                    "export",
                    UUID.randomUUID(),
                    "SUCCESS",
                    Instant.parse("2025-01-03T00:00:00Z"),
                    UUID.randomUUID(),
                    null,
                    "standard",
                ),
            )
            retention.scheduledSweep()
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select count(*) from audit_retention_decisions where institution_id = ?",
                ).use { statement ->
                    statement.setObject(1, secondInstitution)
                    statement.executeQuery().use { rows ->
                        assertTrue(rows.next())
                        assertEquals(3L, rows.getLong(1))
                    }
                }
            }
        }
    }

    private companion object {
        private fun event(
            eventId: UUID,
            institution: UUID,
            action: String,
            actor: String,
        ): AuditIngestionService.AuditEvent =
            AuditIngestionService.AuditEvent(
                eventId,
                actor,
                institution,
                action,
                UUID.randomUUID(),
                "SUCCESS",
                Instant.now(),
                UUID.randomUUID(),
                "synthetic reason",
                "standard",
            )

        private fun event(
            eventId: UUID,
            institution: UUID,
            action: String,
            target: UUID,
            occurredAt: Instant,
        ): AuditIngestionService.AuditEvent =
            AuditIngestionService.AuditEvent(
                eventId,
                "student-opaque",
                institution,
                action,
                target,
                "SUCCESS",
                occurredAt,
                UUID.randomUUID(),
                "synthetic reason",
                "required-evidence",
            )

        private fun recoveringDataSource(delegate: DataSource, unavailable: AtomicBoolean): DataSource =
            Proxy.newProxyInstance(
                DataSource::class.java.classLoader,
                arrayOf(DataSource::class.java),
            ) { _, method, args ->
                if ("getConnection" == method.name && unavailable.get()) {
                    throw SQLException("synthetic audit storage outage")
                }
                try {
                    if (args == null) method.invoke(delegate) else method.invoke(delegate, *args)
                } catch (failure: InvocationTargetException) {
                    throw failure.cause ?: failure
                }
            } as DataSource
    }
}
