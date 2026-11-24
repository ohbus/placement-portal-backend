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

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PlatformAccessDatabaseIntegrationTest {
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
                assertTrue(hasTable(connection, "authorization_projection_watermarks"));
                assertTrue(hasColumn(connection, "authorization_projection_watermarks", "stream"));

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
            assertEquals(PlatformError.INVALID_REQUEST, invalidPagination.error());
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
            assertEquals(1, topology.listDepartments(admin, university, 25, null, "support", correlationId, null).items().size());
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
            Authentication withoutMfa = Authentication.build("admin-without-mfa", List.of("platform-super-admin"),
                    Map.of("iss", "https://issuer.example/realms/hei"));
            PlatformException missingMfa = assertThrows(PlatformException.class,
                    () -> institutionService.list(withoutMfa, 25, null, "support", correlationId, null));
            assertEquals(PlatformError.MFA_REQUIRED, missingMfa.error());

            AuthorizationProjectionListener listener = new AuthorizationProjectionListener(dataSource, new ObjectMapper());
            String membershipEvent = "{\"id\":\"00000000-0000-0000-0000-000000000020\",\"data\":{"
                    + "\"principalId\":\"00000000-0000-0000-0000-000000000020\","
                    + "\"institutionId\":\"00000000-0000-0000-0000-000000000002\","
                    + "\"roleId\":\"00000000-0000-0000-0000-000000000002\",\"active\":true}}";
            listener.membershipChanged(membershipEvent);
            listener.membershipChanged("{\"id\":\"00000000-0000-0000-0000-000000000020\",\"data\":{"
                    + "\"principalId\":\"00000000-0000-0000-0000-000000000020\","
                    + "\"institutionId\":\"00000000-0000-0000-0000-000000000002\","
                    + "\"roleId\":\"00000000-0000-0000-0000-000000000002\",\"active\":false}}");
            listener.roleChanged("{\"id\":\"00000000-0000-0000-0000-000000000021\",\"data\":{"
                    + "\"roleId\":\"00000000-0000-0000-0000-000000000002\",\"name\":\"institution-operator\",\"active\":true}}");
            listener.permissionChanged("{\"id\":\"00000000-0000-0000-0000-000000000022\",\"data\":{"
                    + "\"permissionId\":\"00000000-0000-0000-0000-000000000101\",\"capability\":\"topology.read\",\"active\":true}}");
            GovernedException corruptEvent = assertThrows(GovernedException.class,
                    () -> listener.roleChanged("not-json"));
            assertEquals("EVENT_CORRUPT", corruptEvent.getMessage());

            Authentication projectedOperator = Authentication.build("projection-subject",
                    List.of("institution-operator"),
                    Map.of("iss", "https://issuer.example/realms/hei"));
            AuthorizationService authorization = new AuthorizationService(dataSource, "synthetic-test-only");
            assertTrue(authorization.hasInstitutionMembership(projectedOperator, otherUniversity));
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
                assertEquals(6, result.getInt(1));
            }

            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("select count(*) from audit_records "
                         + "where action = 'topology.institution.list' and outcome = 'SUCCESS'")) {
                assertTrue(result.next());
                assertEquals(1, result.getInt(1));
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

            PlatformException missingBounds = assertThrows(PlatformException.class,
                    () -> auditSearch.search(admin, 10, null, null, "2030-01-01T00:00:00Z", null, null,
                            null, null, null, null, null, null, "support audit", correlationId, null));
            assertEquals(PlatformError.INVALID_REQUEST, missingBounds.error());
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

    private static boolean hasTable(Connection connection, String table) throws Exception {
        try (var statement = connection.prepareStatement("select 1 from information_schema.tables "
                + "where table_name = ?")) {
            statement.setString(1, table);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }
}
