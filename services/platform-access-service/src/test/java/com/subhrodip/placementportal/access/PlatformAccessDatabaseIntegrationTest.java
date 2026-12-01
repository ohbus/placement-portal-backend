package com.subhrodip.placementportal.access;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.subhrodip.placementportal.errors.GovernedException;
import io.micronaut.http.HttpResponse;
import io.micronaut.security.authentication.Authentication;
import org.flywaydb.core.Flyway;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PlatformAccessDatabaseIntegrationTest {
    @Test
    void preservesLegacyIdempotencyRowsWhenApplyingNamespaceMigration() throws Exception {
        assumeTrue("true".equalsIgnoreCase(System.getProperty("TESTCONTAINERS_ENABLED",
                        System.getenv("TESTCONTAINERS_ENABLED"))),
                "set TESTCONTAINERS_ENABLED=true to run Docker-backed integration coverage");

        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure()
                    .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .target("9")
                    .load()
                    .migrate();
            try (Connection connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 var statement = connection.prepareStatement(
                         "insert into idempotency_records(idempotency_key, intent_hash, result_json, created_at) "
                                 + "values (?, ?, '{}'::jsonb, now())")) {
                statement.setString(1, "legacy-key-1");
                statement.setString(2, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
                statement.executeUpdate();
            }
            Flyway.configure()
                    .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .load()
                    .migrate();
            try (Connection connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 var statement = connection.prepareStatement(
                         "select operation, scope_type, idempotency_key from idempotency_records "
                                 + "where idempotency_key = ?")) {
                statement.setString(1, "legacy-key-1");
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals("legacy", result.getString("operation"));
                    assertEquals("LEGACY", result.getString("scope_type"));
                    assertEquals("legacy-key-1", result.getString("idempotency_key"));
                }
            }
        }
    }

    @Test
    void migratesReliabilityColumnsAndPreservesOutboxState() throws Exception {
        assumeTrue("true".equalsIgnoreCase(System.getProperty("TESTCONTAINERS_ENABLED",
                        System.getenv("TESTCONTAINERS_ENABLED"))),
                "set TESTCONTAINERS_ENABLED=true to run Docker-backed integration coverage");

        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure()
                    .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .load()
                    .migrate();

            try (Connection connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 Statement statement = connection.createStatement()) {
                assertTrue(hasColumn(connection, "outbox_events", "retry_status"));
                assertTrue(hasColumn(connection, "outbox_events", "error_name"));
                assertTrue(hasColumn(connection, "audit_records", "scope_institution_id"));
                assertTrue(hasColumn(connection, "audit_records", "actor_issuer"));
                assertTrue(hasColumn(connection, "audit_records", "scope_type"));
                assertTrue(hasColumn(connection, "inbox_events", "retry_status"));
                assertEquals("YES", columnNullability(connection, "inbox_events", "processed_at"));
                assertTrue(hasColumn(connection, "inbox_events", "topic"));
                assertTrue(hasColumn(connection, "inbox_events", "payload"));
                assertTrue(hasColumn(connection, "inbox_events", "max_attempts"));
                assertTrue(hasColumn(connection, "inbox_events", "next_retry_at"));
                assertTrue(hasColumn(connection, "inbox_events", "dead_lettered_at"));
                assertTrue(hasColumn(connection, "inbox_events", "processing_started_at"));
                assertTrue(hasTable(connection, "authorization_projection_watermarks"));
                assertTrue(hasColumn(connection, "authorization_projection_watermarks", "stream"));
                assertTrue(hasTable(connection, "authorization_event_quarantine"));
                assertTrue(hasConstraint(connection, "inbox_events", "inbox_events_attempts_bounds"));
                assertTrue(hasConstraint(connection, "inbox_events", "inbox_events_retry_status_values"));

                statement.executeUpdate("insert into outbox_events (event_id, topic, event_key, payload, available_at) "
                        + "values ('00000000-0000-0000-0000-000000000099', 'topology.campus.v1', "
                        + "'00000000-0000-0000-0000-000000000001', '{}'::jsonb, now())");
                statement.executeUpdate("update outbox_events set attempts = 1, retry_status = 'RETRY_PENDING', "
                        + "error_code = 'COMMUNICATION_ERROR', error_name = 'OUTBOX_PUBLISH_FAILED' "
                        + "where event_id = '00000000-0000-0000-0000-000000000099'");

                try (ResultSet result = statement.executeQuery("select retry_status, error_name from outbox_events "
                        + "where event_id = '00000000-0000-0000-0000-000000000099'")) {
                    assertTrue(result.next());
                    assertEquals("RETRY_PENDING", result.getString("retry_status"));
                    assertEquals("OUTBOX_PUBLISH_FAILED", result.getString("error_name"));
                }
            }

            PGSimpleDataSource dataSource = dataSource(postgres);
            seedTopology(dataSource);
            TopologyService topology = new TopologyService(dataSource, new ObjectMapper(),
                    new AuthorizationService(dataSource, "synthetic-test-only"));
            Authentication admin = Authentication.build("admin-subject", List.of("platform-super-admin"),
                    Map.of("iss", "https://issuer.example/realms/hei", "mfa_assurance", "MFA_RECENT",
                            "mfa_assurance_source", "synthetic-test-only"));
            UUID correlationId = UUID.fromString("00000000-0000-0000-0000-000000000010");
            UUID university = UUID.fromString("00000000-0000-0000-0000-000000000001");
            UUID college = UUID.fromString("00000000-0000-0000-0000-000000000003");
            UUID secondCollege = UUID.fromString("00000000-0000-0000-0000-000000000004");

            PlatformException missingScope = assertThrows(PlatformException.class,
                    () -> topology.listCampuses(admin, null, 25, null, "support", correlationId, null));
            assertEquals(PlatformError.INVALID_REQUEST, missingScope.error());
            PlatformException invalidPagination = assertThrows(PlatformException.class,
                    () -> topology.listCampuses(admin, university, 0, null, "support", correlationId, null));
            assertEquals(PlatformError.PAGINATION_INVALID, invalidPagination.error());
            PlatformException invalidCursor = assertThrows(PlatformException.class,
                    () -> topology.listCampuses(admin, university, 25, "not-a-uuid", "support", correlationId, null));
            assertEquals(PlatformError.INVALID_CURSOR, invalidCursor.error());

            CampusCommand campus = new CampusCommand(university, "North Campus", true, "support", "MFA_RECENT");
            TopologyService.CreateCampusResult firstCampus = topology.createCampus(admin, campus, "campus-key-1",
                    correlationId, "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
            TopologyService.CreateCampusResult duplicateCampus = topology.createCampus(admin, campus, "campus-key-1",
                    correlationId, null);
            assertEquals(firstCampus.campus().campusId(), duplicateCampus.campus().campusId());
            assertTrue(duplicateCampus.duplicate());

            TopologyService.CreateCampusResult sharedKeyCampus = topology.createCampus(admin,
                    new CampusCommand(college, "Shared-Key Campus", true, "support", "MFA_RECENT"),
                    "shared-key-1", correlationId, null);
            assertFalse(sharedKeyCampus.duplicate());
            TopologyService.CreateCampusResult sharedKeySecondTenant = topology.createCampus(admin,
                    new CampusCommand(secondCollege, "Shared-Key Second Tenant Campus", true,
                            "support", "MFA_RECENT"), "shared-key-1", correlationId, null);
            assertFalse(sharedKeySecondTenant.duplicate());
            TopologyService.CreateDepartmentResult sharedKeyDepartment = topology.createDepartment(admin,
                    new DepartmentCommand(university, firstCampus.campus().campusId(), "Shared-Key Department",
                            true, "support", "MFA_RECENT"), "shared-key-1", correlationId, null);
            assertFalse(sharedKeyDepartment.duplicate());
            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement(
                         "select count(*) from idempotency_records where idempotency_key = ?")) {
                statement.setString(1, "shared-key-1");
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals(3, result.getInt(1));
                }
            }
            PlatformException reasonConflict = assertThrows(PlatformException.class,
                    () -> topology.createCampus(admin,
                            new CampusCommand(university, "North Campus", true, "different-purpose", "MFA_RECENT"),
                            "campus-key-1", correlationId, null));
            assertEquals(PlatformError.IDEMPOTENCY_CONFLICT, reasonConflict.error());

            CampusCommand concurrentCampus = new CampusCommand(university, "Concurrent Campus", true,
                    "concurrent-create", "MFA_RECENT");
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
                Future<TopologyService.CreateCampusResult> firstConcurrent = executor.submit(() -> {
                    start.await();
                    return topology.createCampus(admin, concurrentCampus, "concurrent-campus-key",
                            correlationId, null);
                });
                Future<TopologyService.CreateCampusResult> secondConcurrent = executor.submit(() -> {
                    start.await();
                    return topology.createCampus(admin, concurrentCampus, "concurrent-campus-key",
                            correlationId, null);
                });
                start.countDown();
                TopologyService.CreateCampusResult firstResult = firstConcurrent.get();
                TopologyService.CreateCampusResult secondResult = secondConcurrent.get();
                assertNotEquals(firstResult.duplicate(), secondResult.duplicate());
                assertEquals(firstResult.campus().campusId(), secondResult.campus().campusId());
            }
            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement(
                         "select count(*) from campuses where name = 'Concurrent Campus'")) {
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals(1, result.getInt(1));
                }
            }

            DepartmentCommand department = new DepartmentCommand(university, firstCampus.campus().campusId(),
                    "Computer Science", true, "support", "MFA_RECENT");
            topology.createDepartment(admin, department, "department-key-1", correlationId, null);
            topology.createRelationship(admin,
                    new RelationshipCommand(college, university, "AFFILIATED_WITH", true, "support", "MFA_RECENT"),
                    "relationship-key-1", correlationId, null);
            topology.createRelationship(admin,
                    new RelationshipCommand(secondCollege, university, "AFFILIATED_WITH", true, "support", "MFA_RECENT"),
                    "relationship-key-2", correlationId, null);
            assertEquals(2, topology.listCampuses(admin, university, 25, null, "support", correlationId, null).items().size());
            assertEquals(2, topology.listDepartments(admin, university, 25, null, "support", correlationId, null).items().size());
            assertEquals(1, topology.listRelationships(admin, college, 25, null, "support", correlationId, null).items().size());

            PlatformException invalidRelationship = assertThrows(PlatformException.class,
                    () -> topology.createRelationship(admin,
                            new RelationshipCommand(university, college, "AFFILIATED_WITH", true, "support", "MFA_RECENT"),
                            "relationship-key-3", correlationId, null));
            assertEquals(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID, invalidRelationship.error());

            Authentication operator = Authentication.build("operator-subject", List.of("institution-operator"),
                    Map.of("iss", "https://issuer.example/realms/hei"));
            UUID otherUniversity = UUID.fromString("00000000-0000-0000-0000-000000000002");
            PlatformException crossTenant = assertThrows(PlatformException.class,
                    () -> topology.listCampuses(operator, otherUniversity, 25, null, "support", correlationId, null));
            assertEquals(PlatformError.RESOURCE_HIDDEN, crossTenant.error(), crossTenant::toString);

            TopologyController topologyController = new TopologyController(topology);
            HttpResponse<?> deniedResponse = topologyController.listCampuses(operator, otherUniversity, 25, null,
                    "support", correlationId.toString(), "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
            assertEquals(PlatformError.RESOURCE_HIDDEN.status().getCode(), deniedResponse.getStatus().getCode());

            InstitutionService institutionService = new InstitutionService(dataSource, new ObjectMapper(),
                    new AuthorizationService(dataSource, "synthetic-test-only"));
            InstitutionCommand institutionCommand = new InstitutionCommand(
                    "  Concurrent University  ", "UNIVERSITY", null, "support institution", "MFA_RECENT");
            CountDownLatch institutionStart = new CountDownLatch(1);
            try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
                Future<InstitutionService.CreateResult> firstInstitution = executor.submit(() -> {
                    institutionStart.await();
                    return institutionService.create(admin, institutionCommand, "institution-key-1",
                            correlationId, correlationId, null);
                });
                Future<InstitutionService.CreateResult> secondInstitution = executor.submit(() -> {
                    institutionStart.await();
                    return institutionService.create(admin, institutionCommand, "institution-key-1",
                            correlationId, correlationId, null);
                });
                institutionStart.countDown();
                InstitutionService.CreateResult firstResult = firstInstitution.get();
                InstitutionService.CreateResult secondResult = secondInstitution.get();
                assertNotEquals(firstResult.duplicate(), secondResult.duplicate());
                assertEquals(firstResult.institution().institutionId(), secondResult.institution().institutionId());
                assertEquals("Concurrent University", firstResult.institution().name());
            }
            PlatformException institutionReasonConflict = assertThrows(PlatformException.class,
                    () -> institutionService.create(admin,
                            new InstitutionCommand("Concurrent University", "UNIVERSITY", null,
                                    "different institution purpose", "MFA_RECENT"),
                            "institution-key-1", correlationId, correlationId, null));
            assertEquals(PlatformError.IDEMPOTENCY_CONFLICT, institutionReasonConflict.error());
            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement(
                         "select count(*) from institutions where name = 'Concurrent University'")) {
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals(1, result.getInt(1));
                }
            }
            InstitutionPage globalPage = institutionService.list(admin, 25, null, "support", correlationId, null);
            assertEquals(5, globalPage.items().size());
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.executeUpdate("update institutions set active = false where institution_id = '00000000-0000-0000-0000-000000000002'");
            }
            assertEquals(5, institutionService.list(admin, 25, null, "support", correlationId, null).items().size());
            PlatformException inactiveRead = assertThrows(PlatformException.class,
                    () -> topology.listCampuses(admin, otherUniversity, 25, null, "support", correlationId, null));
            assertEquals(PlatformError.INSTITUTION_INACTIVE, inactiveRead.error());
            PlatformException inactiveMutation = assertThrows(PlatformException.class,
                    () -> topology.createCampus(admin,
                            new CampusCommand(otherUniversity, "Inactive Campus", true, "support", "MFA_RECENT"),
                            "inactive-campus-key", correlationId, null));
            assertEquals(PlatformError.INSTITUTION_INACTIVE, inactiveMutation.error());
            PlatformException inactiveRelationship = assertThrows(PlatformException.class,
                    () -> topology.createRelationship(admin,
                            new RelationshipCommand(college, otherUniversity, "AFFILIATED_WITH", true,
                                    "support", "MFA_RECENT"), "inactive-relationship-key", correlationId, null));
            assertEquals(PlatformError.INSTITUTION_INACTIVE, inactiveRelationship.error());
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.executeUpdate("update institutions set active = true where institution_id = '00000000-0000-0000-0000-000000000002'");
            }
            Authentication withoutMfa = Authentication.build("admin-without-mfa", List.of("platform-super-admin"),
                    Map.of("iss", "https://issuer.example/realms/hei"));
            PlatformException missingMfa = assertThrows(PlatformException.class,
                    () -> institutionService.list(withoutMfa, 25, null, "support", correlationId, null));
            assertEquals(PlatformError.MFA_REQUIRED, missingMfa.error());

            AuthorizationProjectionListener listener = new AuthorizationProjectionListener(dataSource, new ObjectMapper(),
                    new AuthorizationService(dataSource, "synthetic-test-only"));
            String membershipEvent = membershipPayload(UUID.fromString("00000000-0000-0000-0000-000000000020"),
                    "00000000-0000-0000-0000-000000000020", "00000000-0000-0000-0000-000000000002",
                    "00000000-0000-0000-0000-000000000002");
            listener.membershipChanged(membershipEvent);
            listener.membershipChanged("{\"id\":\"00000000-0000-0000-0000-000000000020\",\"data\":{"
                    + "\"principalId\":\"00000000-0000-0000-0000-000000000020\","
                    + "\"institutionId\":\"00000000-0000-0000-0000-000000000002\","
                    + "\"roleId\":\"00000000-0000-0000-0000-000000000002\",\"active\":false}}");
            listener.roleChanged(rolePayload(UUID.fromString("00000000-0000-0000-0000-000000000021"),
                    UUID.fromString("00000000-0000-0000-0000-000000000002")));
            listener.permissionChanged(permissionPayload(UUID.fromString("00000000-0000-0000-0000-000000000022"),
                    UUID.fromString("00000000-0000-0000-0000-000000000101")));
            listener.roleChanged("not-json");
            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement("select raw_payload, payload_digest, error_code, error_name "
                         + "from authorization_event_quarantine where raw_payload = ?")) {
                statement.setString(1, "not-json");
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals("not-json", result.getString("raw_payload"));
                    assertEquals("0c21a879c732a67910d80988df4919d794f6a070aab610ef865032a28046b021",
                            result.getString("payload_digest"));
                    assertEquals("DATA_CONSISTENCY_ERROR", result.getString("error_code"));
                    assertEquals("EVENT_CORRUPT", result.getString("error_name"));
                }
            }
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("select count(*) from roles")) {
                assertTrue(result.next());
                assertEquals(4, result.getInt(1));
            }

            Authentication projectedOperator = Authentication.build("projection-subject",
                    List.of("institution-operator"),
                    Map.of("iss", "https://issuer.example/realms/hei"));
            AuthorizationService authorization = new AuthorizationService(dataSource, "synthetic-test-only");
            assertTrue(authorization.hasInstitutionMembership(projectedOperator, otherUniversity));
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.executeUpdate("update institutions set active = false where institution_id = '00000000-0000-0000-0000-000000000002'");
            }
            assertFalse(authorization.hasInstitutionMembership(projectedOperator, otherUniversity));
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.executeUpdate("update institutions set active = true where institution_id = '00000000-0000-0000-0000-000000000002'");
            }
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.executeUpdate("update authorization_projection_watermarks set updated_at = now() - interval '6 minutes' "
                        + "where stream = 'membership'");
            }
            assertFalse(authorization.hasInstitutionMembership(projectedOperator, otherUniversity));

            try (Connection connection = dataSource.getConnection();
                 Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("select active from memberships "
                         + "where principal_id = '00000000-0000-0000-0000-000000000020'")) {
                assertTrue(result.next());
                assertTrue(result.getBoolean("active"));
            }
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("select count(*) from inbox_events "
                         + "where event_id = '00000000-0000-0000-0000-000000000020' "
                         + "and consumer = 'platform-access-authorization'")) {
                assertTrue(result.next());
                assertEquals(1, result.getInt(1));
            }

            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("select count(*) from outbox_events "
                         + "where topic like 'topology.%' and event_id <> '00000000-0000-0000-0000-000000000099'")) {
                assertTrue(result.next());
                assertEquals(9, result.getInt(1));
            }

            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("select count(*) from audit_records "
                         + "where action = 'topology.institution.list' and outcome = 'SUCCESS'")) {
                assertTrue(result.next());
                assertEquals(2, result.getInt(1));
            }

            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("select count(*) from audit_records "
                         + "where action = 'topology.campus.list' and outcome = 'SUCCESS'")) {
                assertTrue(result.next());
                assertEquals(1, result.getInt(1));
            }

            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("select count(*) from audit_records "
                         + "where action = 'topology.campus.list' and outcome = 'DENIED'")) {
                assertTrue(result.next());
                assertEquals(1, result.getInt(1));
            }

            AuditSearchService auditSearch = new AuditSearchService(dataSource,
                    new AuthorizationService(dataSource, "synthetic-test-only"));
            String auditFrom = Instant.now().minus(Duration.ofDays(1)).toString();
            String auditTo = Instant.now().plus(Duration.ofDays(1)).toString();
            UUID legacyAuditId = UUID.fromString("00000000-0000-0000-0000-000000000098");
            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement("""
                         insert into audit_records(audit_id, actor_id, actor_issuer, actor_subject, action, outcome,
                             reason, correlation_id, traceparent, created_at, scope_type, scope_institution_id)
                         values (?, ?, ?, ?, ?, 'SUCCESS', ?, ?, ?, now(), null, null)
                         """)) {
                statement.setObject(1, legacyAuditId);
                statement.setString(2, "legacy-subject");
                statement.setString(3, "https://issuer.example/realms/hei");
                statement.setString(4, "legacy-subject");
                statement.setString(5, "legacy.audit");
                statement.setString(6, "legacy row");
                statement.setObject(7, correlationId);
                statement.setString(8, null);
                statement.executeUpdate();
            }
            AuditPage legacyAuditPage = auditSearch.search(admin, 10, null, auditFrom, auditTo, null, null,
                    "legacy.audit", "SUCCESS", null, null, null, null, "support audit", correlationId, null);
            assertTrue(legacyAuditPage.items().isEmpty());

            AuditPage auditPage = auditSearch.search(admin, 10, null,
                    auditFrom, auditTo, null, "admin-subject",
                    "topology.institution.list", "SUCCESS", correlationId, null, null,
                    "GLOBAL_PROVIDER", "support audit", correlationId, null);
            assertTrue(auditPage.items().stream().allMatch(item -> "GLOBAL_PROVIDER".equals(item.scope())));
            assertTrue(auditPage.items().stream().noneMatch(item -> item.action().equals("audit.search") && item.outcome().equals("SUCCESS")));
            assertTrue(auditPage.items().stream().allMatch(item -> item.actorIssuer() != null));

            AuditPage firstAuditPage = auditSearch.search(admin, 1, null, auditFrom, auditTo, null, null,
                    null, null, null, null, null, null, "support audit", correlationId, null);
            assertTrue(firstAuditPage.items().stream().allMatch(item -> "GLOBAL_PROVIDER".equals(item.scope())));
            assertTrue(firstAuditPage.hasNext());
            AuditPage secondAuditPage = auditSearch.search(admin, 1, firstAuditPage.nextCursor(), auditFrom, auditTo,
                    null, null, null, null, null, null, null, null, "support audit", correlationId, null);
            assertTrue(secondAuditPage.items().stream().noneMatch(item ->
                    item.auditId().equals(firstAuditPage.items().get(0).auditId())));

            AuditPage institutionAudit = auditSearch.search(admin, 10, null,
                    auditFrom, auditTo, null, null,
                    "topology.campus.create", "SUCCESS", null, null, university,
                    "INSTITUTION", "support audit", correlationId, null);
            assertTrue(institutionAudit.items().stream().allMatch(item -> "INSTITUTION".equals(item.scope())));
            assertTrue(institutionAudit.items().stream().allMatch(item -> university.equals(item.institutionId())));

            PlatformException missingInstitutionScope = assertThrows(PlatformException.class,
                    () -> auditSearch.search(admin, 10, null, auditFrom, auditTo, null, null,
                            null, null, null, null, university, "GLOBAL_PROVIDER", "support audit", correlationId, null));
            assertEquals(PlatformError.INVALID_REQUEST, missingInstitutionScope.error());
            PlatformException missingInstitutionId = assertThrows(PlatformException.class,
                    () -> auditSearch.search(admin, 10, null, auditFrom, auditTo, null, null,
                            null, null, null, null, null, "INSTITUTION", "support audit", correlationId, null));
            assertEquals(PlatformError.INVALID_REQUEST, missingInstitutionId.error());

            PlatformException missingBounds = assertThrows(PlatformException.class,
                    () -> auditSearch.search(admin, 10, null, null, "2030-01-01T00:00:00Z", null, null,
                            null, null, null, null, null, null, "support audit", correlationId, null));
            assertEquals(PlatformError.INVALID_REQUEST, missingBounds.error());
            PlatformException invalidAuditPagination = assertThrows(PlatformException.class,
                    () -> auditSearch.search(admin, 0, null, auditFrom, auditTo, null, null,
                            null, null, null, null, null, null, "support audit", correlationId, null));
            assertEquals(PlatformError.PAGINATION_INVALID, invalidAuditPagination.error());
            PlatformException missingReason = assertThrows(PlatformException.class,
                    () -> auditSearch.search(admin, 10, null, auditFrom, auditTo,
                            null, null, null, null, null, null, null, null, null, correlationId, null));
            assertEquals(PlatformError.ACCESS_REASON_REQUIRED, missingReason.error());

            AtomicBoolean failFirstPublish = new AtomicBoolean(true);
            PlatformEventProducer recoveringProducer = (PlatformEventProducer) Proxy.newProxyInstance(
                    PlatformAccessDatabaseIntegrationTest.class.getClassLoader(),
                    new Class<?>[]{PlatformEventProducer.class},
                    (proxy, method, arguments) -> {
                        if (method.getName().equals("campusCreated") && failFirstPublish.getAndSet(false)) {
                            throw new RuntimeException("synthetic broker outage");
                        }
                        return new RecordMetadata(new TopicPartition("topology.campus.v1", 0), 0, 0, 0L, 0, 0);
                    });
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.executeUpdate("update outbox_events set published_at = now(), retry_status = 'PUBLISHED' "
                        + "where published_at is null");
                statement.executeUpdate("insert into outbox_events(event_id, topic, event_key, payload, attempts, available_at, "
                        + "retryable, max_attempts, retry_status) values "
                        + "('00000000-0000-0000-0000-000000000030', 'topology.campus.v1', 'campus-retry', '{}'::jsonb, 0, now(), true, 3, 'PENDING')");
            }
            OutboxPublisher publisher = new OutboxPublisher(dataSource, recoveringProducer);
            publisher.publishAvailable();
            assertOutboxState(dataSource, "00000000-0000-0000-0000-000000000030", "RETRY_PENDING",
                    "OUTBOX_PUBLISH_FAILED", "RETRYABLE");
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.executeUpdate("update outbox_events set available_at = now() "
                        + "where event_id = '00000000-0000-0000-0000-000000000030'");
                statement.executeUpdate("insert into outbox_events(event_id, topic, event_key, payload, attempts, available_at, "
                        + "correlation_id, traceparent, retryable, max_attempts, retry_status) values "
                        + "('00000000-0000-0000-0000-000000000031', 'unknown.topic.v1', 'bad-event', '{}'::jsonb, 0, now(), "
                        + "'00000000-0000-0000-0000-000000000010', "
                        + "'00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01', true, 1, 'PENDING')");
            }
            publisher.publishAvailable();
            assertOutboxState(dataSource, "00000000-0000-0000-0000-000000000030", "PUBLISHED", null, null);
            assertOutboxState(dataSource, "00000000-0000-0000-0000-000000000031", "DEAD_LETTER",
                    "EVENT_CORRUPT", "MALFORMED");
        }
    }

    @Test
    void rejectsAuditRecordUpdatesAndDeletes() throws Exception {
        try (PostgreSQLContainer<?> postgres = migratedPostgres()) {
            UUID auditId = UUID.fromString("00000000-0000-0000-0000-000000000099");
            UUID correlationId = UUID.fromString("00000000-0000-0000-0000-000000000010");
            try (Connection connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 var statement = connection.prepareStatement("insert into audit_records "
                         + "(audit_id, actor_id, action, outcome, reason, correlation_id, created_at) "
                         + "values (?, ?, 'audit.test', 'SUCCESS', ?, ?, now())")) {
                statement.setObject(1, auditId);
                statement.setString(2, "synthetic-audit-actor");
                statement.setString(3, "immutability test");
                statement.setObject(4, correlationId);
                statement.executeUpdate();
            }

            SQLException updateFailure;
            try (Connection connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 var statement = connection.prepareStatement(
                         "update audit_records set reason = 'tampered' where audit_id = ?")) {
                statement.setObject(1, auditId);
                updateFailure = assertThrows(SQLException.class, statement::executeUpdate);
            }
            assertEquals("55000", updateFailure.getSQLState());

            SQLException deleteFailure;
            try (Connection connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 var statement = connection.prepareStatement(
                         "delete from audit_records where audit_id = ?")) {
                statement.setObject(1, auditId);
                deleteFailure = assertThrows(SQLException.class, statement::executeUpdate);
            }
            assertEquals("55000", deleteFailure.getSQLState());

            SQLException truncateFailure;
            try (Connection connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 var statement = connection.createStatement()) {
                truncateFailure = assertThrows(SQLException.class,
                        () -> statement.executeUpdate("truncate table audit_records"));
            }
            assertEquals("55000", truncateFailure.getSQLState());

            try (Connection connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 var statement = connection.prepareStatement(
                         "select action, reason from audit_records where audit_id = ?")) {
                statement.setObject(1, auditId);
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals("audit.test", result.getString("action"));
                    assertEquals("immutability test", result.getString("reason"));
                    assertFalse(result.next());
                }
            }
        }
    }

    @Test
    void retriesDueAuthorizationProjection() throws Exception {
        try (PostgreSQLContainer<?> postgres = migratedPostgres()) {
            PGSimpleDataSource dataSource = dataSource(postgres);
            seedTopology(dataSource);
            AuthorizationProjectionListener listener = new AuthorizationProjectionListener(dataSource, new ObjectMapper(),
                    new AuthorizationService(dataSource, "synthetic-test-only"));
            UUID eventId = UUID.fromString("00000000-0000-0000-0000-000000000060");
            String payload = membershipPayload(eventId, "00000000-0000-0000-0000-000000000020",
                    "00000000-0000-0000-0000-000000000002", "00000000-0000-0000-0000-000000000002");
            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement("insert into inbox_events(event_id, consumer, topic, payload, "
                         + "processed_at, attempts, max_attempts, retry_status, next_retry_at) values (?, ?, ?, cast(? as jsonb), "
                         + "null, 1, 5, 'RETRY_PENDING', now() - interval '1 second')")) {
                statement.setObject(1, eventId);
                statement.setString(2, "platform-access-authorization");
                statement.setString(3, "identity.membership.v1");
                statement.setString(4, payload);
                statement.executeUpdate();
            }

            listener.retryDueProjections();

            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement("select retry_status, processed_at from inbox_events "
                         + "where event_id = ? and consumer = ?")) {
                statement.setObject(1, eventId);
                statement.setString(2, "platform-access-authorization");
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals("PROCESSED", result.getString("retry_status"));
                    assertNotNull(result.getTimestamp("processed_at"));
                }
            }
            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement("select count(*) from memberships where principal_id = ? "
                         + "and institution_id = ? and role_id = ? and active")) {
                statement.setObject(1, UUID.fromString("00000000-0000-0000-0000-000000000020"));
                statement.setObject(2, UUID.fromString("00000000-0000-0000-0000-000000000002"));
                statement.setObject(3, UUID.fromString("00000000-0000-0000-0000-000000000002"));
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals(1, result.getInt(1));
                }
            }
        }
    }

    @Test
    void deadLettersCorruptDueAuthorizationProjection() throws Exception {
        try (PostgreSQLContainer<?> postgres = migratedPostgres()) {
            PGSimpleDataSource dataSource = dataSource(postgres);
            seedTopology(dataSource);
            AuthorizationProjectionListener listener = new AuthorizationProjectionListener(dataSource, new ObjectMapper(),
                    new AuthorizationService(dataSource, "synthetic-test-only"));
            UUID eventId = UUID.fromString("00000000-0000-0000-0000-000000000070");
            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement("insert into inbox_events(event_id, consumer, topic, payload, "
                         + "processed_at, attempts, max_attempts, retry_status, next_retry_at) values (?, ?, "
                         + "'identity.membership.v1', '{}'::jsonb, null, 1, 5, 'RETRY_PENDING', now() - interval '1 second')")) {
                statement.setObject(1, eventId);
                statement.setString(2, "platform-access-authorization");
                statement.executeUpdate();
            }

            listener.retryDueProjections();

            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement("select retry_status from inbox_events "
                         + "where event_id = ? and consumer = ?")) {
                statement.setObject(1, eventId);
                statement.setString(2, "platform-access-authorization");
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals("DEAD_LETTERED", result.getString("retry_status"));
                }
            }
            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement("select count(*) from authorization_event_quarantine "
                         + "where topic = ? and error_name = ?")) {
                statement.setString(1, "identity.membership.v1");
                statement.setString(2, "EVENT_CORRUPT");
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals(1, result.getInt(1));
                }
            }
        }
    }

    @Test
    void replaysDeadLetterOnceAndAuditsOutcome() throws Exception {
        try (PostgreSQLContainer<?> postgres = migratedPostgres()) {
            PGSimpleDataSource dataSource = dataSource(postgres);
            seedTopology(dataSource);
            AuthorizationProjectionListener listener = new AuthorizationProjectionListener(dataSource, new ObjectMapper(),
                    new AuthorizationService(dataSource, "synthetic-test-only"));
            UUID eventId = UUID.fromString("00000000-0000-0000-0000-000000000061");
            UUID correlationId = UUID.fromString("00000000-0000-0000-0000-000000000062");
            Authentication admin = Authentication.build("synthetic-replay-subject", List.of("platform-super-admin"),
                    Map.of("iss", "https://issuer.example/realms/hei", "mfa_assurance", "MFA_RECENT",
                            "mfa_assurance_source", "synthetic-test-only"));
            String payload = membershipPayload(eventId, "00000000-0000-0000-0000-000000000020",
                    "00000000-0000-0000-0000-000000000002", "00000000-0000-0000-0000-000000000002");
            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement("insert into inbox_events(event_id, consumer, topic, payload, "
                         + "processed_at, attempts, max_attempts, retry_status, dead_lettered_at, replay_eligible) values (?, ?, ?, cast(? as jsonb), "
                         + "null, 5, 5, 'DEAD_LETTERED', now(), true)")) {
                statement.setObject(1, eventId);
                statement.setString(2, "platform-access-authorization");
                statement.setString(3, "identity.membership.v1");
                statement.setString(4, payload);
                statement.executeUpdate();
            }
            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement("insert into authorization_event_quarantine("
                         + "quarantine_id, event_id, consumer, topic, raw_payload, payload_digest, error_code, error_name, "
                         + "attempts, max_attempts, retry_status, dead_lettered_at, created_at, updated_at) "
                         + "values (?, ?, ?, ?, ?, ?, ?, ?, 5, 5, 'DEAD_LETTERED', now(), now(), now())")) {
                statement.setObject(1, UUID.randomUUID());
                statement.setObject(2, eventId);
                statement.setString(3, "platform-access-authorization");
                statement.setString(4, "identity.membership.v1");
                statement.setString(5, payload);
                statement.setString(6, sha256(payload));
                statement.setString(7, "DATA_CONSISTENCY_ERROR");
                statement.setString(8, "EVENT_CORRUPT");
                statement.executeUpdate();
            }
            listener.replay(eventId, admin, "synthetic replay", correlationId,
                    "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");

            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement("select retry_status, processed_at from inbox_events "
                         + "where event_id = ? and consumer = ?")) {
                statement.setObject(1, eventId);
                statement.setString(2, "platform-access-authorization");
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals("PROCESSED", result.getString("retry_status"));
                    assertNotNull(result.getTimestamp("processed_at"));
                }
            }
            assertReplayAudit(dataSource, eventId, correlationId, "SUCCESS", 1);

            try (Connection connection = dataSource.getConnection();
                 var statement = connection.prepareStatement("select retry_status, replayed_at, replay_actor, replay_reason "
                         + "from authorization_event_quarantine where event_id = ?")) {
                statement.setObject(1, eventId);
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals("REPLAYED", result.getString("retry_status"));
                    assertNotNull(result.getTimestamp("replayed_at"));
                    assertEquals("synthetic-replay-subject", result.getString("replay_actor"));
                    assertEquals("synthetic replay", result.getString("replay_reason"));
                }
            }

            assertEquals(1, countMembership(dataSource, "00000000-0000-0000-0000-000000000020",
                    "00000000-0000-0000-0000-000000000002", "00000000-0000-0000-0000-000000000002"));
            listener.retryDueProjections();
            assertEquals(1, countMembership(dataSource, "00000000-0000-0000-0000-000000000020",
                    "00000000-0000-0000-0000-000000000002", "00000000-0000-0000-0000-000000000002"));

            GovernedException duplicateReplay = assertThrows(GovernedException.class,
                    () -> listener.replay(eventId, admin, "synthetic replay", correlationId,
                            "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"));
            assertEquals("DUPLICATE_EVENT", duplicateReplay.getMessage());
            assertReplayAudit(dataSource, eventId, correlationId, "SUCCESS", 1);
            assertReplayAudit(dataSource, eventId, correlationId, "DENIED", 1);
        }
    }

    private static void assertOutboxState(PGSimpleDataSource dataSource, String eventId, String retryStatus,
                                          String errorName, String failureClass) throws Exception {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("select published_at, retry_status, error_name, failure_class "
                     + "from outbox_events where event_id = ?")) {
            statement.setObject(1, UUID.fromString(eventId));
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                if ("PUBLISHED".equals(retryStatus)) {
                    assertTrue(result.getTimestamp("published_at") != null);
                }
                assertEquals(retryStatus, result.getString("retry_status"));
                if (errorName != null) {
                    assertEquals(errorName, result.getString("error_name"));
                    assertEquals(failureClass, result.getString("failure_class"));
                }
            }
        }
    }

    private static PGSimpleDataSource dataSource(PostgreSQLContainer<?> postgres) {
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setURL(postgres.getJdbcUrl());
        dataSource.setUser(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        return dataSource;
    }

    private static PostgreSQLContainer<?> migratedPostgres() {
        assumeTrue("true".equalsIgnoreCase(System.getProperty("TESTCONTAINERS_ENABLED",
                        System.getenv("TESTCONTAINERS_ENABLED"))),
                "set TESTCONTAINERS_ENABLED=true to run Docker-backed integration coverage");
        PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");
        postgres.start();
        Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .load()
                .migrate();
        return postgres;
    }

    private static String membershipPayload(UUID eventId, String principalId, String institutionId, String roleId) {
        return "{\"specversion\":\"1.0\",\"id\":\"" + eventId + "\",\"type\":\"identity.membership.changed\",\"source\":\"platform-access-service\",\"time\":\"2026-01-01T00:00:00Z\",\"subject\":\"membership\",\"schemaVersion\":\"v1\",\"aggregateId\":\"" + roleId + "\",\"institutionId\":\"" + institutionId + "\",\"actorId\":\"synthetic-test\",\"correlationId\":\"" + eventId + "\",\"causationId\":\"" + eventId + "\",\"datacontenttype\":\"application/json\",\"data\":{\"principalId\":\"" + principalId + "\",\"institutionId\":\"" + institutionId + "\",\"roleId\":\"" + roleId + "\",\"active\":true}}";
    }

    private static String rolePayload(UUID eventId, UUID roleId) {
        return "{\"specversion\":\"1.0\",\"id\":\"" + eventId + "\",\"type\":\"identity.role.changed\",\"source\":\"platform-access-service\",\"time\":\"2026-01-01T00:00:00Z\",\"subject\":\"role\",\"schemaVersion\":\"v1\",\"aggregateId\":\"" + roleId + "\",\"institutionId\":\"00000000-0000-0000-0000-000000000002\",\"actorId\":\"synthetic-test\",\"correlationId\":\"" + eventId + "\",\"causationId\":\"" + eventId + "\",\"datacontenttype\":\"application/json\",\"data\":{\"roleId\":\"" + roleId + "\",\"name\":\"institution-operator\",\"active\":true}}";
    }

    private static String permissionPayload(UUID eventId, UUID permissionId) {
        return "{\"specversion\":\"1.0\",\"id\":\"" + eventId + "\",\"type\":\"identity.permission.changed\",\"source\":\"platform-access-service\",\"time\":\"2026-01-01T00:00:00Z\",\"subject\":\"permission\",\"schemaVersion\":\"v1\",\"aggregateId\":\"" + permissionId + "\",\"institutionId\":\"00000000-0000-0000-0000-000000000002\",\"actorId\":\"synthetic-test\",\"correlationId\":\"" + eventId + "\",\"causationId\":\"" + eventId + "\",\"datacontenttype\":\"application/json\",\"data\":{\"permissionId\":\"" + permissionId + "\",\"capability\":\"topology.read\",\"active\":true}}";
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static int countMembership(PGSimpleDataSource dataSource, String principalId, String institutionId,
                                       String roleId) throws Exception {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("select count(*) from memberships where principal_id = ? "
                     + "and institution_id = ? and role_id = ? and active")) {
            statement.setObject(1, UUID.fromString(principalId));
            statement.setObject(2, UUID.fromString(institutionId));
            statement.setObject(3, UUID.fromString(roleId));
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                return result.getInt(1);
            }
        }
    }

    private static void assertReplayAudit(PGSimpleDataSource dataSource, UUID eventId, UUID correlationId,
                                          String outcome, int expectedCount) throws Exception {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("select count(*) from audit_records where action = ? "
                     + "and target_id = ? and correlation_id = ? and outcome = ?")) {
            statement.setString(1, "authorization.projection.replay");
            statement.setObject(2, eventId);
            statement.setObject(3, correlationId);
            statement.setString(4, outcome);
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                assertEquals(expectedCount, result.getInt(1));
            }
        }
    }

    private static void seedTopology(PGSimpleDataSource dataSource) throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("insert into institutions(institution_id, name, type, active, created_at, updated_at) "
                    + "values ('00000000-0000-0000-0000-000000000001', 'University One', 'UNIVERSITY', true, now(), now()), "
                    + "('00000000-0000-0000-0000-000000000002', 'University Two', 'UNIVERSITY', true, now(), now()), "
                    + "('00000000-0000-0000-0000-000000000003', 'College One', 'COLLEGE', true, now(), now()), "
                    + "('00000000-0000-0000-0000-000000000004', 'College Two', 'COLLEGE', true, now(), now())");
            statement.executeUpdate("insert into principals(principal_id, issuer, subject, created_at) values "
                    + "('00000000-0000-0000-0000-000000000010', 'https://issuer.example/realms/hei', 'operator-subject', now())");
            statement.executeUpdate("insert into principals(principal_id, issuer, subject, created_at) values "
                    + "('00000000-0000-0000-0000-000000000020', 'https://issuer.example/realms/hei', 'projection-subject', now())");
            statement.executeUpdate("insert into memberships(membership_id, principal_id, institution_id, role_id, active, created_at) "
                    + "values ('00000000-0000-0000-0000-000000000011', '00000000-0000-0000-0000-000000000010', "
                    + "'00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002', true, now())");
            statement.executeUpdate("insert into authorization_projection_watermarks(consumer, stream, last_event_id, updated_at) "
                    + "values ('platform-access-authorization', 'membership', '00000000-0000-0000-0000-000000000041', now()), "
                    + "('platform-access-authorization', 'role', '00000000-0000-0000-0000-000000000042', now()), "
                    + "('platform-access-authorization', 'permission', '00000000-0000-0000-0000-000000000043', now())");
        }
    }

    private static boolean hasColumn(Connection connection, String table, String column) throws Exception {
        try (var statement = connection.prepareStatement("select 1 from information_schema.columns "
                + "where table_name = ? and column_name = ?")) {
            statement.setString(1, table);
            statement.setString(2, column);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static String columnNullability(Connection connection, String table, String column) throws Exception {
        try (var statement = connection.prepareStatement("select is_nullable from information_schema.columns "
                + "where table_name = ? and column_name = ?")) {
            statement.setString(1, table);
            statement.setString(2, column);
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                return result.getString("is_nullable");
            }
        }
    }

    private static boolean hasTable(Connection connection, String table) throws Exception {
        try (var statement = connection.prepareStatement("select 1 from information_schema.tables "
                + "where table_name = ?")) {
            statement.setString(1, table);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static boolean hasConstraint(Connection connection, String table, String constraint) throws Exception {
        try (var statement = connection.prepareStatement("select 1 from pg_constraint constraint_info "
                + "join pg_class table_info on table_info.oid = constraint_info.conrelid "
                + "where table_info.relname = ? and constraint_info.conname = ?")) {
            statement.setString(1, table);
            statement.setString(2, constraint);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }
}
