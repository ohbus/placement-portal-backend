package com.subhrodip.placementportal.assessment;

import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.token.jwt.generator.JwtTokenGenerator;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.clients.producer.RecordMetadata;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AssessmentServicePostgresTest {
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID OTHER_INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID COURSE = UUID.fromString("00000000-0000-0000-0000-000000000011");
    private static final UUID TERM = UUID.fromString("00000000-0000-0000-0000-000000000012");
    private static final UUID STUDENT = UUID.fromString("00000000-0000-0000-0000-000000000013");
    private DataSource dataSource;
    private AssessmentService service;

    @BeforeAll
    static void startDatabase() {
        POSTGRES.start();
    }

    @AfterAll
    static void stopDatabase() {
        POSTGRES.stop();
    }

    @BeforeEach
    void migrate() {
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser(POSTGRES.getUsername());
        source.setPassword(POSTGRES.getPassword());
        dataSource = source;
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "truncate table assessment_outbox,assessment_audit,assessment_idempotency,transcript_documents,result_versions,marks,examinations,assessment_scheme_components,assessment_schemes")) {
            statement.executeUpdate();
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
        service = new AssessmentService(dataSource);
    }

    @Test
    void gatesPublicationAndPreservesCorrectionHistory() {
        Authentication operator = operator(INSTITUTION, "MFA_RECENT");
        UUID scheme = service.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, "Final", BigDecimal.valueOf(40), BigDecimal.valueOf(100), "setup"),
                "scheme-key-1");
        UUID examination = service.createExamination(operator,
                new ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup"), "exam-key-1");
        service.recordMark(operator, new MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.valueOf(85), "entry"),
                "mark-key-1");
        assertThrows(AssessmentException.class, () -> service.publish(operator, INSTITUTION, examination, STUDENT,
                "publish-key-1", "publish attempt"));
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "REVIEWED", "review-key-1", "review");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "MODERATED", "moderate-key-1", "moderate");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "APPROVED", "approve-key-1", "approve");
        ResultView first = service.publish(operator, INSTITUTION, examination, STUDENT, "publish-key-1", "publish");
        assertEquals("B", first.grade());
        assertEquals(first.resultId(), service.publish(operator, INSTITUTION, examination, STUDENT,
                "publish-key-1", "publish retry").resultId());
        assertEnvelope("assessment.result.published", first.resultId());
        Authentication authority = Authentication.build("authority", List.of("assessment-authority"),
                Map.of("institution_id", INSTITUTION.toString(), "mfa_assurance", "MFA_RECENT"));
        ResultView corrected = service.correctPublished(authority, INSTITUTION, first.resultId(), BigDecimal.valueOf(95),
                "correction-key-1", "approved correction");
        assertEquals("A", corrected.grade());
        assertEquals(2, corrected.version());
        assertNotEquals(first.resultId(), corrected.resultId());
        assertEquals("B", service.getResult(operator, INSTITUTION, first.resultId(), "history").grade());
        assertThrows(SQLException.class, () -> {
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "update result_versions set mark = 0 where result_id = ?")) {
                statement.setObject(1, first.resultId());
                statement.executeUpdate();
            }
        });
    }

    @Test
    void acceptsSignedRealmRoleForSchemeCreationAndDeniesUnauthorizedRequests() throws Exception {
        String issuer = "https://synthetic.example.test";
        String audience = "assessment-result-service";
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of(
                "micronaut.server.port", -1,
                "datasources.default.url", POSTGRES.getJdbcUrl(),
                "datasources.default.username", POSTGRES.getUsername(),
                "datasources.default.password", POSTGRES.getPassword(),
                "flyway.datasources.default.enabled", false,
                "micronaut.security.token.jwt.claims-validators.issuer", issuer,
                "micronaut.security.token.jwt.claims-validators.audience", audience,
                "MICRONAUT_SECURITY_TOKEN_JWT_SIGNATURES_JWKS_KEYCLOAK_URL", "http://127.0.0.1:9/test-jwks",
                "micronaut.security.token.jwt.signatures.secret.generator.secret",
                "synthetic-assessment-signing-key-with-at-least-thirty-two-bytes"));
             HttpClient client = HttpClient.newHttpClient()) {
            assertEquals(401, createSchemeStatus(server, client, null));
            JwtTokenGenerator generator = server.getApplicationContext().getBean(JwtTokenGenerator.class);
            assertEquals(200, createSchemeStatus(server, client,
                    schemeToken(generator, issuer, audience, INSTITUTION, "institution-operator")));
            assertEquals(403, createSchemeStatus(server, client,
                    schemeToken(generator, issuer, audience, INSTITUTION, "student")));
            assertEquals(403, createSchemeStatus(server, client,
                    schemeToken(generator, issuer, audience, OTHER_INSTITUTION, "institution-operator")));
        }
    }

    private static String schemeToken(JwtTokenGenerator generator, String issuer, String audience, UUID institution,
                                      String role) {
        return generator.generateToken(Map.of("iss", issuer, "aud", audience, "sub", "synthetic-assessment-user",
                "exp", Instant.now().plusSeconds(120).getEpochSecond(), "institution_id", institution.toString(),
                "realm_access", Map.of("roles", List.of(role)))).orElseThrow();
    }

    private static int createSchemeStatus(EmbeddedServer server, HttpClient client, String token) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(server.getURI().resolve("/api/v1/assessment/schemes"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", "synthetic-http-scheme")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"institutionId":"%s","name":"Final","passMark":40,"maxMark":100,"reason":"setup"}
                        """.formatted(INSTITUTION)));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private void assertEnvelope(String eventType, UUID aggregateId) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "select event_type,payload::text from assessment_outbox where aggregate_id=?")) {
            statement.setObject(1, aggregateId);
            try (var resultSet = statement.executeQuery()) {
                assertEquals(true, resultSet.next());
                assertEquals(eventType, resultSet.getString(1));
                String payload = resultSet.getString(2);
                assertEquals(true, payload.contains("\"specversion\""));
                assertEquals(true, payload.contains("\"1.0\""));
                assertEquals(true, payload.contains("\"type\""));
                assertEquals(true, payload.contains(eventType));
                assertEquals(true, payload.contains("\"privacy\""));
                assertEquals(false, payload.contains("operator"));
            }
        } catch (SQLException exception) {
            throw new IllegalStateException(exception);
        }
    }

    @Test
    void transcriptIsPrivateExpiringAndTenantScoped() throws SQLException {
        Authentication operator = operator(INSTITUTION, "MFA_RECENT");
        UUID scheme = service.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, "Final", BigDecimal.valueOf(40), BigDecimal.valueOf(100), "setup"),
                "scheme-key-2");
        UUID examination = service.createExamination(operator,
                new ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup"), "exam-key-2");
        service.recordMark(operator, new MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.valueOf(95), "entry"),
                "mark-key-2");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "REVIEWED", "review-key-2", "review");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "MODERATED", "moderate-key-2", "moderate");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "APPROVED", "approve-key-2", "approve");
        String correlationId = "00000000-0000-0000-0000-000000000030";
        String traceparent = "00-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbb-01";
        service.publish(operator, INSTITUTION, examination, STUDENT, "publish-key-2", "publish",
                correlationId, traceparent);
        TranscriptView transcript = service.generateTranscript(operator, INSTITUTION, STUDENT,
                "transcript-key-1", "download", correlationId, traceparent);
        List<String> published = new ArrayList<>();
        AssessmentEventProducer producer = new AssessmentEventProducer() {
            private RecordMetadata acknowledge(String topic, String payload) {
                published.add(topic + ":" + payload);
                return new RecordMetadata(new TopicPartition(topic, 0), 0, 0, 0L, 0, 0);
            }

            @Override public RecordMetadata resultPublished(String aggregateId, String payload) {
                return acknowledge("assessment.result.published.v1", payload);
            }

            @Override public RecordMetadata resultCorrected(String aggregateId, String payload) {
                return acknowledge("assessment.result.corrected.v1", payload);
            }

            @Override public RecordMetadata transcriptGenerated(String aggregateId, String payload) {
                return acknowledge("assessment.transcript.generated.v1", payload);
            }

            @Override public RecordMetadata deadLetter(String aggregateId, String payload) {
                return acknowledge("assessment.events.v1.dlq", payload);
            }
        };
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "insert into assessment_outbox(event_id,institution_id,aggregate_id,event_type,payload,created_at,published) "
                        + "values (?,?,?,?,?::jsonb,now(),false)")) {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, INSTITUTION);
            statement.setObject(3, transcript.resultVersionId());
            statement.setString(4, "assessment.result.published");
            statement.setString(5, "{}");
            statement.executeUpdate();
            statement.setObject(1, UUID.randomUUID());
            statement.setString(4, "assessment.result.corrected");
            statement.executeUpdate();
        }
        new AssessmentOutboxPublisher(dataSource, producer).publishAvailable();
        assertTrue(published.stream().anyMatch(event -> event.startsWith("assessment.transcript.generated.v1:")));
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "select published from assessment_outbox where event_type='assessment.transcript.generated'")) {
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertTrue(rows.getBoolean(1));
            }
        }
        assertThrows(AssessmentException.class, () -> service.generateTranscript(operator, INSTITUTION, STUDENT,
                "transcript-invalid-context", "download", correlationId, null));
        assertEquals("private://transcripts/" + transcript.transcriptId(), transcript.documentReference());
        assertEquals(transcript.transcriptId(), service.getTranscript(operator, INSTITUTION, transcript.transcriptId(), "download").transcriptId());
        assertEquals(transcript.transcriptId(), service.generateTranscript(operator, INSTITUTION, STUDENT,
                "transcript-key-1", "download retry").transcriptId());
        assertEquals(transcript.transcriptId(), service.generateTranscript(operator, INSTITUTION, STUDENT,
                "transcript-key-2", "download retry with a new key").transcriptId());
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "select count(*) from transcript_documents where institution_id=? and student_id=?")) {
            statement.setObject(1, INSTITUTION);
            statement.setObject(2, STUDENT);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
        } catch (SQLException exception) {
            throw new IllegalStateException(exception);
        }
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "select payload::text from assessment_outbox where aggregate_id=? and event_type=?")) {
            statement.setObject(1, transcript.transcriptId());
            statement.setString(2, "assessment.transcript.generated");
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                String payload = rows.getString(1);
                assertTrue(payload.contains(correlationId), payload);
                assertTrue(payload.contains(traceparent), payload);
                assertTrue(!payload.contains("documentBytes"));
            }
        } catch (SQLException exception) {
            throw new IllegalStateException(exception);
        }
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "select correlation_id,traceparent from assessment_audit where target_id=? and operation=?")) {
            statement.setObject(1, transcript.transcriptId());
            statement.setString(2, "assessment.transcript.generate");
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(UUID.fromString(correlationId), rows.getObject(1, UUID.class));
                assertEquals(traceparent, rows.getString(2));
            }
        } catch (SQLException exception) {
            throw new IllegalStateException(exception);
        }
        assertThrows(AssessmentException.class, () -> service.getTranscript(operator, OTHER_INSTITUTION,
                transcript.transcriptId(), "cross tenant"));
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "update transcript_documents set expires_at=now() where transcript_id=?")) {
            statement.setObject(1, transcript.transcriptId());
            statement.executeUpdate();
        } catch (SQLException exception) {
            throw new IllegalStateException(exception);
        }
        assertThrows(AssessmentException.class, () -> service.getTranscript(operator, INSTITUTION,
                transcript.transcriptId(), "expired"));
    }

    @Test
    void concurrentTranscriptGenerationCreatesOneArtifact() throws Exception {
        Authentication operator = operator(INSTITUTION, "MFA_RECENT");
        UUID scheme = service.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, "Concurrent", BigDecimal.valueOf(40), BigDecimal.valueOf(100), "setup"),
                "scheme-concurrent");
        UUID examination = service.createExamination(operator,
                new ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup"), "exam-concurrent");
        service.recordMark(operator, new MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.valueOf(95), "entry"),
                "mark-concurrent");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "REVIEWED", "review-concurrent", "review");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "MODERATED", "moderate-concurrent", "moderate");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "APPROVED", "approve-concurrent", "approve");
        service.publish(operator, INSTITUTION, examination, STUDENT, "publish-concurrent", "publish");
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("create function test_transcript_delay() returns trigger language plpgsql as $$ begin perform pg_sleep(0.2); return new; end $$");
            statement.executeUpdate("create trigger test_transcript_delay before insert on transcript_documents for each row execute function test_transcript_delay()");
        }

        int callers = 8;
        CountDownLatch ready = new CountDownLatch(callers);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(callers);
        try {
            List<Future<TranscriptView>> futures = new ArrayList<>();
            for (int index = 0; index < callers; index++) {
                String key = "transcript-concurrent-" + index;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return service.generateTranscript(operator, INSTITUTION, STUDENT, key, "download");
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            TranscriptView first = futures.get(0).get();
            TranscriptView second = futures.get(1).get();
            assertEquals(first.transcriptId(), second.transcriptId());
        } finally {
            executor.shutdownNow();
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.executeUpdate("drop trigger if exists test_transcript_delay on transcript_documents");
                statement.executeUpdate("drop function if exists test_transcript_delay()");
            }
        }
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "select count(*) from transcript_documents where institution_id=? and student_id=?")) {
            statement.setObject(1, INSTITUTION);
            statement.setObject(2, STUDENT);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
        }
    }

    @Test
    void transcriptInsertFailureFailsClosed() throws Exception {
        Authentication operator = operator(INSTITUTION, "MFA_RECENT");
        UUID scheme = service.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, "Failure", BigDecimal.valueOf(40), BigDecimal.valueOf(100), "setup"),
                "scheme-failure");
        UUID examination = service.createExamination(operator,
                new ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup"), "exam-failure");
        service.recordMark(operator, new MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.valueOf(95), "entry"),
                "mark-failure");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "REVIEWED", "review-failure", "review");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "MODERATED", "moderate-failure", "moderate");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "APPROVED", "approve-failure", "approve");
        service.publish(operator, INSTITUTION, examination, STUDENT, "publish-failure", "publish");
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("create function test_transcript_failure() returns trigger language plpgsql as $$ begin raise exception 'synthetic insert failure' using errcode = '22000'; end $$");
            statement.executeUpdate("create trigger test_transcript_failure before insert on transcript_documents for each row execute function test_transcript_failure()");
        }
        try {
            AssessmentException failure = assertThrows(AssessmentException.class, () -> service.generateTranscript(
                    operator, INSTITUTION, STUDENT, "transcript-failure", "download"));
            assertEquals(AssessmentError.DATABASE_UNAVAILABLE, failure.error());
        } finally {
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.executeUpdate("drop trigger if exists test_transcript_failure on transcript_documents");
                statement.executeUpdate("drop function if exists test_transcript_failure()");
            }
        }
    }

    @Test
    void retriesAreIdempotentAndInvalidTransitionsAreRejected() {
        Authentication operator = operator(INSTITUTION, "MFA_RECENT");
        AssessmentSchemeCommand schemeCommand = new AssessmentSchemeCommand(INSTITUTION, "Final",
                BigDecimal.valueOf(40), BigDecimal.valueOf(100), "setup");
        UUID scheme = service.createScheme(operator, schemeCommand, "scheme-key-3");
        assertEquals(scheme, service.createScheme(operator, schemeCommand, "scheme-key-3"));
        ExaminationCommand examCommand = new ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup");
        UUID examination = service.createExamination(operator, examCommand, "exam-key-3");
        assertThrows(AssessmentException.class, () -> service.recordMark(operator,
                new MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.valueOf(85), "entry",
                        Map.of("overall", BigDecimal.valueOf(85))), "overall-component-map"));
        assertEquals(examination, service.createExamination(operator, examCommand, "exam-key-3"));
        MarkCommand markCommand = new MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.valueOf(85), "entry");
        UUID mark = service.recordMark(operator, markCommand, "mark-key-3");
        assertEquals(mark, service.recordMark(operator, markCommand, "mark-key-3"));
        assertThrows(AssessmentException.class, () -> service.advanceMark(operator, INSTITUTION, examination, STUDENT,
                "MODERATED", "bad-transition-1", "bad transition"));
        assertThrows(AssessmentException.class, () -> service.advanceMark(operator, INSTITUTION, examination, STUDENT,
                "UNKNOWN", "bad-state-1", "bad state"));
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "REVIEWED", "review-key-3", "review");
        assertEquals(mark, service.advanceMark(operator, INSTITUTION, examination, STUDENT,
                "REVIEWED", "review-key-3", "review retry"));
    }

    @Test
    void weightedComponentsBecomeThePublishedMark() {
        Authentication operator = operator(INSTITUTION, "MFA_RECENT");
        UUID scheme = service.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, "Weighted", BigDecimal.valueOf(40), BigDecimal.valueOf(100),
                        "setup", List.of(new ComponentWeight("written", BigDecimal.valueOf(60)),
                                new ComponentWeight("oral", BigDecimal.valueOf(40)))),
                "weighted-scheme-1");
        UUID examination = service.createExamination(operator,
                new ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup"),
                "weighted-exam-1");
        assertThrows(AssessmentException.class, () -> service.recordMark(operator,
                new MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.ZERO, "entry",
                        Map.of("written", BigDecimal.valueOf(90))), "weighted-mark-missing"));
        assertThrows(AssessmentException.class, () -> service.recordMark(operator,
                new MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.ZERO, "entry",
                        Map.of("written", BigDecimal.valueOf(90), "oral", BigDecimal.valueOf(101))),
                "weighted-mark-range"));
        assertThrows(AssessmentException.class, () -> service.recordMark(operator,
                new MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.ZERO, "entry",
                        Map.of("written", BigDecimal.valueOf(90), "oral", BigDecimal.valueOf(70), "extra", BigDecimal.ONE)),
                "weighted-mark-extra"));
        service.recordMark(operator, new MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.ZERO, "entry",
                Map.of("written", BigDecimal.valueOf(90), "oral", BigDecimal.valueOf(70))), "weighted-mark-1");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "REVIEWED", "weighted-review-1", "review");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "MODERATED", "weighted-moderate-1", "moderate");
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "APPROVED", "weighted-approve-1", "approve");
        ResultView result = service.publish(operator, INSTITUTION, examination, STUDENT,
                "weighted-publish-1", "publish");
        assertEquals(BigDecimal.valueOf(82).setScale(2), result.mark());
        assertEquals("B", result.grade());
    }

    @Test
    void invalidCommandsAndDatabaseFailuresFailClosed() {
        Authentication operator = operator(INSTITUTION, "MFA_RECENT");
        assertThrows(AssessmentException.class, () -> service.createScheme(operator, null, "valid-key-1"));
        assertThrows(AssessmentException.class, () -> service.createScheme(operator,
                new AssessmentSchemeCommand(null, "x", BigDecimal.ONE, BigDecimal.TEN, "r"), "valid-key-2"));
        assertThrows(AssessmentException.class, () -> service.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, " ", BigDecimal.ONE, BigDecimal.TEN, "r"), "valid-key-3"));
        assertThrows(AssessmentException.class, () -> service.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, "x", null, BigDecimal.TEN, "r"), "valid-key-4"));
        assertThrows(AssessmentException.class, () -> service.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE, null, "r"), "valid-key-5"));
        assertThrows(AssessmentException.class, () -> service.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE.negate(), BigDecimal.TEN, "r"), "valid-key-6"));
        assertThrows(AssessmentException.class, () -> service.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.valueOf(11), BigDecimal.TEN, "r"), "valid-key-7"));
        assertThrows(AssessmentException.class, () -> service.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE, BigDecimal.TEN, "r"), null));
        assertThrows(AssessmentException.class, () -> service.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE, BigDecimal.TEN, "r"), "short"));
        assertThrows(AssessmentException.class, () -> service.createExamination(operator, null, "valid-key-8"));
        assertThrows(AssessmentException.class, () -> service.recordMark(operator, null, "valid-key-9"));
        assertThrows(AssessmentException.class, () -> service.advanceMark(operator, null, UUID.randomUUID(), STUDENT,
                "REVIEWED", "valid-key-10", "reason"));
        assertThrows(AssessmentException.class, () -> service.publish(operator, null, UUID.randomUUID(), STUDENT,
                "valid-key-11", "reason"));
        assertThrows(AssessmentException.class, () -> service.correctPublished(operator, null, UUID.randomUUID(),
                BigDecimal.ONE, "valid-key-12", "reason"));
        assertThrows(AssessmentException.class, () -> service.generateTranscript(operator, null, STUDENT,
                "valid-key-13", "reason"));
        assertThrows(AssessmentException.class, () -> service.getTranscript(operator, null, UUID.randomUUID(), "reason"));
        assertThrows(AssessmentException.class, () -> service.getResult(operator, null, UUID.randomUUID(), "reason"));

        AssessmentService failing = new AssessmentService(new FailingDataSource());
        AssessmentSchemeCommand scheme = new AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE,
                BigDecimal.TEN, "reason");
        assertThrows(AssessmentException.class, () -> failing.createScheme(operator, scheme, "failure-key-1"));
        assertThrows(AssessmentException.class, () -> failing.createExamination(operator,
                new ExaminationCommand(INSTITUTION, UUID.randomUUID(), COURSE, TERM, Instant.now(), "reason"), "failure-key-2"));
        assertThrows(AssessmentException.class, () -> failing.recordMark(operator,
                new MarkCommand(INSTITUTION, UUID.randomUUID(), STUDENT, BigDecimal.ONE, "reason"), "failure-key-3"));
        assertThrows(AssessmentException.class, () -> failing.publish(operator, INSTITUTION, UUID.randomUUID(), STUDENT,
                "failure-key-4", "reason"));
        assertThrows(AssessmentException.class, () -> failing.correctPublished(operator, INSTITUTION, UUID.randomUUID(),
                BigDecimal.ONE, "failure-key-5", "reason"));
        assertThrows(AssessmentException.class, () -> failing.generateTranscript(operator, INSTITUTION, STUDENT,
                "failure-key-6", "reason"));
        assertThrows(AssessmentException.class, () -> failing.getTranscript(operator, INSTITUTION, UUID.randomUUID(), "reason"));
        assertThrows(AssessmentException.class, () -> failing.getResult(operator, INSTITUTION, UUID.randomUUID(), "reason"));
    }

    @Test
    void missingAggregatesAndConflictingRetriesFailClosed() {
        Authentication operator = operator(INSTITUTION, "MFA_RECENT");
        UUID missingExam = UUID.randomUUID();
        UUID missingStudent = UUID.randomUUID();
        assertThrows(AssessmentException.class, () -> service.advanceMark(operator, INSTITUTION, missingExam,
                missingStudent, "REVIEWED", "missing-mark-1", "review"));
        assertThrows(AssessmentException.class, () -> service.publish(operator, INSTITUTION, missingExam,
                missingStudent, "missing-publish-1", "publish"));
        Authentication staleMfa = operator(INSTITUTION, "MFA_STALE");
        assertThrows(AssessmentException.class, () -> service.publish(staleMfa, INSTITUTION, missingExam,
                missingStudent, "missing-publish-2", "publish"));
        assertThrows(AssessmentException.class, () -> service.generateTranscript(operator, INSTITUTION,
                missingStudent, "missing-transcript-1", "download"));
        assertThrows(AssessmentException.class, () -> service.getResult(operator, INSTITUTION, UUID.randomUUID(), "read"));
        assertThrows(AssessmentException.class, () -> service.getTranscript(operator, INSTITUTION, UUID.randomUUID(), "read"));

        AssessmentSchemeCommand first = new AssessmentSchemeCommand(INSTITUTION, "First", BigDecimal.ONE,
                BigDecimal.TEN, "setup");
        service.createScheme(operator, first, "conflict-key-1");
        assertThrows(AssessmentException.class, () -> service.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, "Different", BigDecimal.ONE, BigDecimal.TEN, "setup"),
                "conflict-key-1"));

        UUID scheme = service.createScheme(operator, new AssessmentSchemeCommand(INSTITUTION, "Second",
                BigDecimal.ONE, BigDecimal.TEN, "setup"), "missing-scheme-1");
        assertThrows(AssessmentException.class, () -> service.createExamination(operator,
                new ExaminationCommand(INSTITUTION, UUID.randomUUID(), COURSE, TERM, Instant.now(), "setup"),
                "unknown-scheme-1"));
        UUID examination = service.createExamination(operator,
                new ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup"), "exam-missing-1");
        assertThrows(AssessmentException.class, () -> service.recordMark(operator,
                new MarkCommand(INSTITUTION, UUID.randomUUID(), STUDENT, BigDecimal.ONE, "entry"),
                "unknown-exam-1"));
        service.recordMark(operator, new MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.ONE, "entry"),
                "mark-missing-1");
        assertThrows(AssessmentException.class, () -> service.correctPublished(operator, INSTITUTION, UUID.randomUUID(),
                BigDecimal.ONE, "correction-missing-1", "correction"));
    }

    @Test
    void poisonedOutboxRetriesThenMovesToDlq() throws SQLException {
        UUID eventId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        List<String> dlq = new ArrayList<>();
        AssessmentEventProducer producer = new AssessmentEventProducer() {
            @Override public RecordMetadata resultPublished(String aggregateId, String payload) {
                throw new IllegalStateException("synthetic broker outage");
            }

            @Override public RecordMetadata resultCorrected(String aggregateId, String payload) {
                throw new IllegalStateException("synthetic broker outage");
            }

            @Override public RecordMetadata transcriptGenerated(String aggregateId, String payload) {
                throw new IllegalStateException("synthetic broker outage");
            }

            @Override public RecordMetadata deadLetter(String aggregateId, String payload) {
                dlq.add(aggregateId);
                return new RecordMetadata(new TopicPartition("assessment.events.v1.dlq", 0), 0, 0, 0L, 0, 0);
            }
        };
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "insert into assessment_outbox(event_id,institution_id,aggregate_id,event_type,payload,created_at,published) "
                        + "values (?,?,?,?,?::jsonb,now(),false)")) {
            statement.setObject(1, eventId);
            statement.setObject(2, INSTITUTION);
            statement.setObject(3, aggregateId);
            statement.setString(4, "assessment.result.published");
            statement.setString(5, "{}");
            statement.executeUpdate();
        }
        AssessmentOutboxPublisher publisher = new AssessmentOutboxPublisher(dataSource, producer);
        for (int attempt = 0; attempt < 3; attempt++) {
            publisher.publishAvailable();
            try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                    "update assessment_outbox set available_at=now()-interval '1 second' where event_id=?")) {
                statement.setObject(1, eventId);
                statement.executeUpdate();
            }
        }
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "select attempts,retry_status,published from assessment_outbox where event_id=?")) {
            statement.setObject(1, eventId);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(3, rows.getInt(1));
                assertEquals("DLQ", rows.getString(2));
                assertEquals(false, rows.getBoolean(3));
            }
        }
        assertEquals(List.of(aggregateId.toString()), dlq);
    }

    private static Authentication operator(UUID institution, String mfa) {
        return Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", institution.toString(), "mfa_assurance", mfa));
    }

    private static final class FailingDataSource implements DataSource {
        @Override
        public Connection getConnection() throws SQLException {
            throw new SQLException("synthetic database outage");
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            throw new SQLException("synthetic database outage");
        }

        @Override
        public PrintWriter getLogWriter() { return null; }

        @Override
        public void setLogWriter(PrintWriter out) { }

        @Override
        public void setLoginTimeout(int seconds) { }

        @Override
        public int getLoginTimeout() { return 0; }

        @Override
        public Logger getParentLogger() { return Logger.getGlobal(); }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException { throw new SQLException("unsupported"); }

        @Override
        public boolean isWrapperFor(Class<?> iface) { return false; }
    }
}
