package com.subhrodip.placementportal.analytics;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnalyticsRecoveryIntegrationTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void preservesCanonicalHistoryAndRetryabilityAcrossRebuildAndReplayFailures() throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .load().migrate();
            PGSimpleDataSource dataSource = new PGSimpleDataSource();
            dataSource.setURL(postgres.getJdbcUrl());
            dataSource.setUser(postgres.getUsername());
            dataSource.setPassword(postgres.getPassword());
            JdbcAnalyticsStore store = new JdbcAnalyticsStore(dataSource);
            AnalyticsProjectionService service = new AnalyticsProjectionService(store, Clock.fixed(NOW, ZoneOffset.UTC));
            AnalyticsScope scope = new AnalyticsScope("synthetic-issuer", "synthetic-provider", null, true,
                    "MFA_RECENT", "synthetic-source", "synthetic recovery", Set.of("platform-super-admin"));
            store.operation("REBUILD", INSTITUTION, null, scope, "RUNNING");
            store.operation("REBUILD", INSTITUTION, null, scope, "RUNNING");
            store.operation("REBUILD", INSTITUTION, null, scope, "SUCCEEDED");
            assertEquals("RUNNING", store.read(INSTITUTION, "enrolment-total", NOW).rebuildState());
            store.operation("REBUILD", INSTITUTION, null, scope, "SUCCEEDED");
            assertEquals("SUCCEEDED", store.read(INSTITUTION, "enrolment-total", NOW).rebuildState());
            ProjectionEvent enrolled = event("student.enrolled", Map.of());
            ProjectionEvent noop = event("attendance.marked", Map.of("shortage", false));
            assertEquals("APPLIED", service.accept(enrolled).outcome());
            assertEquals("ACKNOWLEDGED", service.accept(noop).outcome());
            assertEquals("DUPLICATE", service.accept(noop).outcome());
            assertEquals(0L, service.query("enrolment-total", INSTITUTION, scope).lagSeconds());

            service.rebuild(INSTITUTION, scope, List.of(enrolled, noop));
            assertEquals("SUCCEEDED", service.query("enrolment-total", INSTITUTION, scope).rebuildState());
            assertEquals("DUPLICATE", service.accept(enrolled).outcome());
            assertThrows(AnalyticsException.class, () -> service.rebuild(INSTITUTION, scope, List.of(enrolled)));
            assertEquals("FAILED", service.query("enrolment-total", INSTITUTION, scope).rebuildState());
            assertEquals(0, BigDecimal.ONE.compareTo(service.query("enrolment-total", INSTITUTION, scope).value()));

            ProjectionEvent overflow = event("finance.payment.updated", Map.of("status", "SUCCEEDED", "amount", "999999999999999999999999"));
            assertThrows(AnalyticsException.class, () -> service.rebuild(INSTITUTION, scope, List.of(enrolled, noop, overflow)));
            assertEquals(0, BigDecimal.ONE.compareTo(service.query("enrolment-total", INSTITUTION, scope).value()));
            try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement();
                 var rows = statement.executeQuery("select count(*) from analytics_events")) {
                assertTrue(rows.next());
                assertEquals(2, rows.getInt(1));
            }

            ProjectionEvent poison = event("finance.payment.updated", Map.of("status", "SUCCEEDED", "amount", "bad"));
            assertEquals("QUARANTINED", service.accept(poison).outcome());
            ProjectionEvent corrected = new ProjectionEvent(poison.eventId(), poison.type(), INSTITUTION, NOW,
                    poison.correlationId(), Map.of("status", "SUCCEEDED", "amount", "999999999999999999999999"));
            assertThrows(AnalyticsException.class, () -> service.replay(corrected, scope));
            ProjectionEvent repaired = new ProjectionEvent(poison.eventId(), poison.type(), INSTITUTION, NOW,
                    poison.correlationId(), Map.of("status", "SUCCEEDED", "amount", "12.50"));
            assertEquals("APPLIED", service.replay(repaired, scope).outcome());
            assertEquals("DUPLICATE", service.replay(repaired, scope).outcome());
            assertEquals(0, new BigDecimal("12.50").compareTo(service.query("fees-demanded-collected-outstanding", INSTITUTION, scope).value()));
            try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                assertThrows(SQLException.class, () -> statement.executeUpdate("delete from analytics_operation_audit"));
                try (var rows = statement.executeQuery("select count(*) from analytics_operation_audit where operation = 'REPLAY' and correlation_id is not null")) {
                    assertTrue(rows.next());
                    assertEquals(6, rows.getInt(1));
                }
            }
        }
    }

    private static ProjectionEvent event(String type, Map<String, Object> data) {
        return new ProjectionEvent(UUID.randomUUID(), type, INSTITUTION, NOW, UUID.randomUUID(), data);
    }
}
