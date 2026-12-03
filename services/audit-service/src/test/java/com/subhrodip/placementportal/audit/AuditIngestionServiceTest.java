package com.subhrodip.placementportal.audit;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class AuditIngestionServiceTest {
    @Test
    void recoversAfterStorageUnavailableAndServiceRestart() {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load().migrate();
            PGSimpleDataSource delegate = new PGSimpleDataSource();
            delegate.setURL(postgres.getJdbcUrl());
            delegate.setUser(postgres.getUsername());
            delegate.setPassword(postgres.getPassword());
            AtomicBoolean unavailable = new AtomicBoolean(true);
            DataSource recovering = recoveringDataSource(delegate, unavailable);
            UUID institution = UUID.randomUUID();
            AuditIngestionService.AuditEvent event = event(UUID.randomUUID(), institution, "notice-delivered",
                    "subject-opaque");

            AuditIngestionService beforeRestart = new AuditIngestionService(recovering);
            assertThrows(AuditIngestionService.AuditIngestionException.class, () -> beforeRestart.ingest(event));

            unavailable.set(false);
            AuditIngestionService afterRestart = new AuditIngestionService(recovering);
            assertEquals(AuditIngestionService.IngestStatus.ACCEPTED, afterRestart.ingest(event).status());
            assertEquals(AuditIngestionService.IngestStatus.DUPLICATE, afterRestart.ingest(event).status());
            AuditIngestionService.AuditEvent recovered = event(UUID.randomUUID(), institution, "notice-replayed",
                    "subject-opaque");
            assertEquals(AuditIngestionService.IngestStatus.ACCEPTED, afterRestart.ingest(recovered).status());
            assertTrue(afterRestart.verifyIntegrity(institution));
            assertEquals(2, afterRestart.search(institution, null, 10).size());
        }
    }

    @Test
    void deduplicatesAndChainsEventsWithoutPersistingRawIdentity() throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load().migrate();
            PGSimpleDataSource dataSource = new PGSimpleDataSource();
            dataSource.setURL(postgres.getJdbcUrl());
            dataSource.setUser(postgres.getUsername());
            dataSource.setPassword(postgres.getPassword());
            AuditIngestionService service = new AuditIngestionService(dataSource);
            UUID institution = UUID.randomUUID();
            UUID eventId = UUID.randomUUID();
            AuditIngestionService.AuditEvent event = event(eventId, institution, "registration", "student-opaque");

            assertEquals(AuditIngestionService.IngestStatus.ACCEPTED, service.ingest(event).status());
            assertEquals(AuditIngestionService.IngestStatus.DUPLICATE, service.ingest(event).status());
            assertTrue(service.verifyIntegrity(institution));
            assertEquals(1, service.search(institution, "registration", 10).size());
            assertEquals(0, service.search(UUID.randomUUID(), null, 10).size());

            AuditIngestionService.AuditEvent second = event(UUID.randomUUID(), institution, "attendance-correction", "student-two");
            service.ingest(second);
            assertTrue(service.verifyIntegrity(institution));
            assertEquals(2, service.search(institution, null, 10).size());
            assertEquals(2, service.searchGlobal(null, null, null, null, null, null, 10).size());
            assertEquals(1, service.searchGlobal(null, null, "registration", null, null, null, 10).size());
            assertThrows(IllegalArgumentException.class,
                    () -> service.searchGlobal(null, null, null, null, Instant.now(),
                            Instant.now().minusSeconds(1), 10));
            AuditIngestionService.AuditEvent stored = service.search(institution, null, null,
                    "attendance-correction", "SUCCESS", Instant.now().minusSeconds(60),
                    Instant.now().plusSeconds(60), 10).getFirst();
            assertEquals("attendance-correction", stored.action());
            assertEquals(1, service.search(institution, stored.actorId(), stored.targetId(), null,
                    "SUCCESS", null, null, 10).size());
            assertEquals(1, service.search(institution, stored.actorId(), stored.targetId(), null,
                    "SUCCESS", null, null, stored.correlationId(), null, 10).size());
            String cursor = AuditIngestionService.cursor(stored);
            assertEquals(1, service.search(institution, null, null, null, null, null, null,
                    null, cursor, 10).size());
            assertEquals(1, service.searchGlobal(null, null, null, null, null, null,
                    stored.correlationId(), null, 10).size());
            assertThrows(IllegalArgumentException.class,
                    () -> service.searchGlobal(null, null, null, null, null, null, null, "invalid", 10));
            assertThrows(IllegalArgumentException.class,
                    () -> service.search(institution, null, null, null, null,
                            Instant.now(), Instant.now().minusSeconds(1), 10));
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement("select actor_id_hash, previous_integrity_hash, integrity_hash from audit_events order by occurred_at, event_id")) {
                try (var rows = statement.executeQuery()) {
                    assertTrue(rows.next());
                    String firstHash = rows.getString("integrity_hash");
                    assertTrue(!rows.getString("actor_id_hash").contains("student-opaque"));
                    assertTrue(rows.next());
                    assertEquals(firstHash, rows.getString("previous_integrity_hash"));
                }
            }
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "alter table audit_events disable trigger audit_events_append_only")) {
                statement.executeUpdate();
            }
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "update audit_events set previous_integrity_hash = 'tampered' where event_id = ?")) {
                statement.setObject(1, eventId);
                statement.executeUpdate();
            }
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "alter table audit_events enable trigger audit_events_append_only")) {
                statement.executeUpdate();
            }
            assertEquals(false, service.verifyIntegrity(institution));
        }
    }

    @Test
    void rejectsConflictingIdentityAndAppendOnlyMutation() throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load().migrate();
            PGSimpleDataSource dataSource = new PGSimpleDataSource();
            dataSource.setURL(postgres.getJdbcUrl());
            dataSource.setUser(postgres.getUsername());
            dataSource.setPassword(postgres.getPassword());
            AuditIngestionService service = new AuditIngestionService(dataSource);
            UUID institution = UUID.randomUUID();
            UUID eventId = UUID.randomUUID();
            service.ingest(event(eventId, institution, "payment", "student-one"));
            assertThrows(AuditIngestionService.AuditIngestionException.class,
                    () -> service.ingest(event(eventId, institution, "payment", "student-two")));
            assertThrows(Exception.class, () -> {
                try (Connection connection = dataSource.getConnection();
                     PreparedStatement statement = connection.prepareStatement("update audit_events set outcome = 'DENIED' where event_id = ?")) {
                    statement.setObject(1, eventId);
                    statement.executeUpdate();
                }
            });
            assertThrows(IllegalArgumentException.class,
                    () -> service.ingest(event(UUID.randomUUID(), institution, "payment", "student@example.test")));
        }
    }

    @Test
    void retentionWorkerRecordsHeldEvidenceWithoutDeletingAuditRows() throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load().migrate();
            PGSimpleDataSource dataSource = new PGSimpleDataSource();
            dataSource.setURL(postgres.getJdbcUrl());
            dataSource.setUser(postgres.getUsername());
            dataSource.setPassword(postgres.getPassword());
            UUID institution = UUID.randomUUID();
            UUID target = UUID.randomUUID();
            UUID hold = UUID.randomUUID();
            AuditIngestionService ingestion = new AuditIngestionService(dataSource);
            ingestion.ingest(event(UUID.randomUUID(), institution, "erasure", target, Instant.now().minus(Duration.ofDays(365))));
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         insert into privacy_holds(hold_id, institution_id, subject_ref, reason, status, applied_by, applied_at)
                         values (?, ?, ?, 'synthetic legal hold', 'ACTIVE', 'retention-test', now())
                         """)) {
                statement.setObject(1, hold);
                statement.setObject(2, institution);
                statement.setString(3, target.toString());
                statement.executeUpdate();
            }
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         select count(h.hold_id) from audit_events e left join privacy_holds h
                         on h.institution_id = e.institution_id and h.subject_ref = e.target_id::text and h.status = 'ACTIVE'
                         where e.institution_id = ? and e.target_id = ? and e.occurred_at <= ?
                         """)) {
                statement.setObject(1, institution);
                statement.setObject(2, target);
                statement.setTimestamp(3, Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")));
                try (var rows = statement.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals(1, rows.getInt(1));
                }
            }
            AuditRetentionService retention = new AuditRetentionService(dataSource,
                    Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
            assertThrows(IllegalArgumentException.class,
                    () -> retention.evaluate(null, Instant.parse("2026-01-01T00:00:00Z"), 100));
            assertThrows(IllegalArgumentException.class,
                    () -> retention.evaluate(institution, null, 100));
            assertThrows(IllegalArgumentException.class,
                    () -> retention.evaluate(institution, Instant.parse("2026-01-01T00:00:00Z"), 0));
            assertEquals(1, retention.evaluate(institution, Instant.parse("2026-01-01T00:00:00Z"), 100));
            assertEquals(0, retention.evaluate(institution, Instant.parse("2026-01-01T00:00:00Z"), 100));
            retention.scheduledSweep();
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         select d.decision, d.hold_id, count(e.event_id)
                         from audit_retention_decisions d
                         join audit_events e on e.event_id = d.event_id
                         where d.institution_id = ?
                         group by d.decision, d.hold_id
                         """)) {
                statement.setObject(1, institution);
                try (var rows = statement.executeQuery()) {
                    assertTrue(rows.next());
                    assertEquals("RETAIN_HELD", rows.getString(1));
                    assertEquals(hold, rows.getObject(2, UUID.class));
                    assertEquals(1, rows.getLong(3));
                }
            }
        }
    }

    private static AuditIngestionService.AuditEvent event(UUID eventId, UUID institution, String action, String actor) {
        return new AuditIngestionService.AuditEvent(eventId, actor, institution, action, UUID.randomUUID(),
                "SUCCESS", Instant.now(), UUID.randomUUID(), "synthetic reason", "standard");
    }

    private static AuditIngestionService.AuditEvent event(UUID eventId, UUID institution, String action, UUID target,
                                                          Instant occurredAt) {
        return new AuditIngestionService.AuditEvent(eventId, "student-opaque", institution, action, target,
                "SUCCESS", occurredAt, UUID.randomUUID(), "synthetic reason", "required-evidence");
    }

    private static DataSource recoveringDataSource(DataSource delegate, AtomicBoolean unavailable) {
        return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[] { DataSource.class },
                (proxy, method, args) -> {
                    if ("getConnection".equals(method.getName()) && unavailable.get()) {
                        throw new SQLException("synthetic audit storage outage");
                    }
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
    }
}
