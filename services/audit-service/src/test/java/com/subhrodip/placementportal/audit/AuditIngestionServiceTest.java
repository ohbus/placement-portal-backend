package com.subhrodip.placementportal.audit;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class AuditIngestionServiceTest {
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

    private static AuditIngestionService.AuditEvent event(UUID eventId, UUID institution, String action, String actor) {
        return new AuditIngestionService.AuditEvent(eventId, actor, institution, action, UUID.randomUUID(),
                "SUCCESS", Instant.now(), UUID.randomUUID(), "synthetic reason", "standard");
    }
}
