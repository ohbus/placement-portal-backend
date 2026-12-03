package com.subhrodip.placementportal.admissions;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.security.authentication.Authentication;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdmissionServiceIntegrationTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID OTHER_INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static final UUID PROGRAMME = UUID.fromString("00000000-0000-0000-0000-000000000201");
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    private static DataSource dataSource;
    private static AdmissionService service;

    @BeforeAll
    static void startDatabase() {
        POSTGRES.start();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration").load().migrate();
        PGSimpleDataSource postgres = new PGSimpleDataSource();
        postgres.setURL(POSTGRES.getJdbcUrl());
        postgres.setUser(POSTGRES.getUsername());
        postgres.setPassword(POSTGRES.getPassword());
        dataSource = postgres;
        service = new AdmissionService(dataSource, new Jackson2ObjectMapperFactory().objectMapper(), "IN");
    }

    @AfterAll
    static void stopDatabase() {
        POSTGRES.stop();
    }

    @BeforeEach
    void cleanDatabase() throws SQLException {
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("truncate table application_transitions, application_verification_decisions, "
                    + "application_documents, outbox_events, audit_records, idempotency_records, applications, "
                    + "admission_cycles, document_references cascade");
        }
    }

    @Test
    void createsAndSubmitsWithDurableDocumentsOutboxAndIdempotency() throws Exception {
        Authentication operator = operator(INSTITUTION);
        AdmissionCycle cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-one"),
                "cycle-key-1", "admissions setup", UUID.randomUUID());
        UUID documentId = UUID.randomUUID();
        seedDocument(documentId, INSTITUTION, "applicant-1", "CLEAN", Instant.now().plusSeconds(3600));
        ApplicationCommand command = new ApplicationCommand(INSTITUTION, cycle.cycleId(), PROGRAMME,
                "applicant-1", List.of(documentId));

        AdmissionApplication submitted = service.submit(operator, command, "application-key-1",
                "application review", UUID.randomUUID(), "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
        assertEquals("SUBMITTED", submitted.state());
        assertEquals(submitted, service.submit(operator, command, "application-key-1", "application review",
                UUID.randomUUID(), null));
        assertEquals(submitted, service.get(operator, INSTITUTION, submitted.applicationId(), "application review"));

        try (Connection connection = dataSource.getConnection();
             var outbox = connection.prepareStatement("select payload::text from outbox_events where event_key = ?");
             var links = connection.prepareStatement("select count(*) from application_documents where application_id = ?")) {
            outbox.setString(1, submitted.applicationId().toString());
            try (ResultSet result = outbox.executeQuery()) {
                assertTrue(result.next());
                assertTrue(result.getString(1).contains("student.application.submitted"));
                assertTrue(result.getString(1).contains(submitted.applicationId().toString()));
                assertNotNull(Instant.parse(new ObjectMapper().readTree(result.getString(1)).get("time").textValue()));
            }
            links.setObject(1, submitted.applicationId());
            try (ResultSet result = links.executeQuery()) {
                assertTrue(result.next());
                assertEquals(1, result.getInt(1));
            }
        }
    }

    @Test
    void documentScanEventsProjectPrivacySafeReferencesIdempotently() throws Exception {
        UUID documentId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String ownerHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String expiresAt = Instant.now().plusSeconds(3600).toString();
        String event = "{\"specversion\":\"1.0\",\"schemaVersion\":\"v1\",\"id\":\"" + eventId + "\","
                + "\"type\":\"document.scan.completed\",\"data\":{"
                + "\"documentId\":\"" + documentId + "\",\"institutionId\":\"" + INSTITUTION
                + "\",\"scanStatus\":\"AVAILABLE\",\"ownerHash\":\"" + ownerHash
                + "\",\"expiresAt\":\"" + expiresAt + "\"}}";

        DocumentReferenceProjection projection = new DocumentReferenceProjection(dataSource, new ObjectMapper());
        projection.consume(event);
        projection.consume(event);

        try (var query = dataSource.getConnection().prepareStatement(
                "select applicant_reference, applicant_reference_hash, scan_status from document_references where document_id = ?")) {
            query.setObject(1, documentId);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("event-projection", rows.getString("applicant_reference"));
                assertEquals(ownerHash, rows.getString("applicant_reference_hash"));
                assertEquals("CLEAN", rows.getString("scan_status"));
                assertFalse(rows.next());
            }
        }
    }

    @Test
    void lifecycleCoversVerificationInformationOfferAcceptWithdrawAndReject() {
        Authentication operator = operator(INSTITUTION);
        AdmissionCycle cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-two"),
                "cycle-key-2", "setup", UUID.randomUUID());

        AdmissionApplication first = submit(operator, cycle, "applicant-2", "submit-2");
        Authentication selfServiceApplicant = applicant("applicant-self", INSTITUTION);
        AdmissionApplication selfSubmitted = service.submit(selfServiceApplicant,
                new ApplicationCommand(INSTITUTION, cycle.cycleId(), PROGRAMME, "applicant-self", List.of()),
                "submit-self", null, UUID.randomUUID(), null);
        assertEquals("SUBMITTED", selfSubmitted.state());
        AdmissionApplication studentSubmitted = service.submit(
                Authentication.build("applicant-student", List.of("student"), Map.of("iss", "https://issuer.example",
                        "verified_self_service", "true")),
                new ApplicationCommand(INSTITUTION, cycle.cycleId(), PROGRAMME, "applicant-student", null),
                "submit-student", null, UUID.randomUUID(), "");
        assertEquals("SUBMITTED", studentSubmitted.state());
        AdmissionApplication mixedRoles = service.submit(
                Authentication.build("operator-mixed", List.of("applicant", "institution-operator"),
                        Map.of("iss", "https://issuer.example", "institution_id", INSTITUTION.toString(),
                                "authorization_projection_fresh", "true")),
                new ApplicationCommand(INSTITUTION, cycle.cycleId(), PROGRAMME, "applicant-mixed", List.of()),
                "submit-mixed", "reason", UUID.randomUUID(), null);
        assertEquals("SUBMITTED", mixedRoles.state());
        first = service.transition(operator, first.applicationId(), transition(INSTITUTION, "START_REVIEW", null, "verified"),
                "transition-2a", "verified", UUID.randomUUID());
        first = service.transition(operator, first.applicationId(), transition(INSTITUTION, "REQUEST_INFORMATION",
                        List.of("transcript"), "need transcript"), "transition-2b", "need transcript", UUID.randomUUID());
        first = service.transition(operator, first.applicationId(), transition(INSTITUTION, "RESUBMIT", List.of(), "resubmitted"),
                "transition-2c", "resubmitted", UUID.randomUUID());
        first = service.transition(operator, first.applicationId(), transition(INSTITUTION, "WAITLIST", List.of(), "wait"),
                "transition-2d", "wait", UUID.randomUUID());
        first = service.transition(operator, first.applicationId(), transition(INSTITUTION, "OFFER", List.of(), "offer"),
                "transition-2e", "offer", UUID.randomUUID());
        assertEquals("OFFERED", first.state());
        first = service.transition(operator, first.applicationId(), transition(INSTITUTION, "ACCEPT", List.of(), "accept"),
                "transition-2f", "accept", UUID.randomUUID());
        assertEquals("ACCEPTED", first.state());
        first = service.transition(operator, first.applicationId(), transition(INSTITUTION, "WITHDRAW", List.of(), "withdraw"),
                "transition-2g", "withdraw", UUID.randomUUID());
        assertEquals("WITHDRAWN", first.state());

        AdmissionApplication second = submit(operator, cycle, "applicant-3", "submit-3");
        assertEquals(second, service.get(applicant("applicant-3", INSTITUTION), INSTITUTION,
                second.applicationId(), null));
        service.transition(operator, second.applicationId(), transition(INSTITUTION, "START_REVIEW", null, "verified"),
                "transition-3a", "verified", UUID.randomUUID());
        second = service.transition(operator, second.applicationId(), transition(INSTITUTION, "OFFER", null, "offer"),
                "transition-3b", "offer", UUID.randomUUID());
        Authentication applicant = applicant("applicant-3", INSTITUTION);
        second = service.transition(applicant, second.applicationId(), transition(INSTITUTION, "ACCEPT", null, "accept"),
                "transition-3c", null, UUID.randomUUID());
        second = service.transition(applicant, second.applicationId(), transition(INSTITUTION, "WITHDRAW", null, "withdraw"),
                "transition-3d", null, UUID.randomUUID());
        assertEquals("WITHDRAWN", second.state());

        AdmissionApplication rejected = submit(operator, cycle, "applicant-4", "submit-4");
        service.transition(operator, rejected.applicationId(), transition(INSTITUTION, "START_REVIEW", null, "verified"),
                "transition-4a", "verified", UUID.randomUUID());
        rejected = service.transition(operator, rejected.applicationId(), transition(INSTITUTION, "REJECT", null, "reject"),
                "transition-4b", "reject", UUID.randomUUID());
        assertEquals("REJECTED", rejected.state());

        assertThrows(AdmissionException.class, () -> AdmissionService.nextState("REJECTED", "WITHDRAW"));
        assertThrows(AdmissionException.class, () -> AdmissionService.nextState("WITHDRAWN", "WITHDRAW"));
        assertThrows(AdmissionException.class, () -> AdmissionService.nextState("SUBMITTED", "RESUBMIT"));
        assertThrows(AdmissionException.class, () -> AdmissionService.nextState("SUBMITTED", "WAITLIST"));
        assertThrows(AdmissionException.class, () -> AdmissionService.nextState("SUBMITTED", "REJECT"));
        assertThrows(AdmissionException.class, () -> AdmissionService.nextState("SUBMITTED", "UNKNOWN"));
    }

    @Test
    void validatesInvalidTransitionsAndVerifiedOfferRequirement() {
        Authentication operator = operator(INSTITUTION);
        AdmissionCycle cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-three"),
                "cycle-key-3", "setup", UUID.randomUUID());
        AdmissionApplication application = submit(operator, cycle, "applicant-5", "submit-5");

        assertThrows(AdmissionException.class, () -> service.transition(operator, application.applicationId(),
                transition(INSTITUTION, "OFFER", null, "offer"), "transition-5a", "offer", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.transition(operator, application.applicationId(),
                transition(INSTITUTION, "START_REVIEW", null, null), "transition-5b", null, UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.transition(operator, application.applicationId(),
                transition(INSTITUTION, "REQUEST_INFORMATION", List.of(), "missing"), "transition-5c", "missing", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.transition(operator, application.applicationId(),
                transition(INSTITUTION, "NOT_AN_ACTION", null, "bad"), "transition-5d", "bad", UUID.randomUUID()));

        service.transition(operator, application.applicationId(), transition(INSTITUTION, "START_REVIEW", null, "verified"),
                "transition-5e", "verified", UUID.randomUUID());
        assertThrows(AdmissionException.class, () -> service.transition(operator, application.applicationId(),
                transition(INSTITUTION, "REQUEST_INFORMATION", null, "missing"), "transition-5f", "missing", UUID.randomUUID()));
    }

    @Test
    void retriesReturnIdempotentResultsAfterLifecycleDependenciesChange() throws Exception {
        Authentication operator = operator(INSTITUTION);
        AdmissionCycle cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-retry"),
                "cycle-retry-key", "setup", UUID.randomUUID());
        AdmissionApplication application = submit(operator, cycle, "retry-applicant", "retry-submit-key");
        ApplicationTransitionCommand review = transition(INSTITUTION, "START_REVIEW", null, "review");

        AdmissionApplication reviewed = service.transition(operator, application.applicationId(), review,
                "retry-transition-key", "review", UUID.randomUUID());
        assertEquals("UNDER_REVIEW", reviewed.state());
        assertEquals(reviewed, service.transition(operator, application.applicationId(), review,
                "retry-transition-key", "review", UUID.randomUUID()));

        AdmissionApplication submittedBeforeClose = service.submit(operator,
                new ApplicationCommand(INSTITUTION, cycle.cycleId(), PROGRAMME, "retry-applicant-2", List.of()),
                "retry-submit-key-2", "submit", UUID.randomUUID(), null);

        try (Connection connection = dataSource.getConnection();
             var update = connection.prepareStatement("update admission_cycles set status = 'CLOSED' where cycle_id = ?")) {
            update.setObject(1, cycle.cycleId());
            update.executeUpdate();
        }
        assertEquals(submittedBeforeClose, service.submit(operator,
                new ApplicationCommand(INSTITUTION, cycle.cycleId(), PROGRAMME, "retry-applicant-2", List.of()),
                "retry-submit-key-2", "submit", UUID.randomUUID(), null));
    }

    @Test
    void rejectsMalformedCommandsAndMissingResources() throws Exception {
        Authentication operator = operator(INSTITUTION);
        Instant now = Instant.now();
        assertThrows(AdmissionException.class, () -> service.createCycle(operator, null, "bad-key-1", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.createCycle(operator,
                new AdmissionCycleCommand(null, "name", now, now.plusSeconds(1)), "bad-key-1a", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.createCycle(operator,
                new AdmissionCycleCommand(INSTITUTION, null, now, now.plusSeconds(1)), "bad-key-1b", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.createCycle(operator,
                new AdmissionCycleCommand(INSTITUTION, "", now, now.plusSeconds(1)), "bad-key-2", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.createCycle(operator,
                new AdmissionCycleCommand(INSTITUTION, "x".repeat(201), now, now.plusSeconds(1)), "bad-key-2a", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.createCycle(operator,
                new AdmissionCycleCommand(INSTITUTION, "name", null, now.plusSeconds(1)), "bad-key-2b", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.createCycle(operator,
                new AdmissionCycleCommand(INSTITUTION, "name", now, null), "bad-key-2c", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.createCycle(operator,
                new AdmissionCycleCommand(INSTITUTION, "name", now, now), "bad-key-3", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.createCycle(operator, cycleCommand(INSTITUTION, "name"), "short", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.createCycle(operator, cycleCommand(INSTITUTION, "name"), null, "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.createCycle(operator, cycleCommand(INSTITUTION, "name"), "x".repeat(129), "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.submit(operator, null, "submit-invalid", "reason", UUID.randomUUID(), null));
        assertThrows(AdmissionException.class, () -> service.submit(operator,
                new ApplicationCommand(INSTITUTION, UUID.randomUUID(), PROGRAMME, "bad reference!", List.of()),
                "submit-invalid-2", "reason", UUID.randomUUID(), null));
        assertThrows(AdmissionException.class, () -> service.submit(operator,
                new ApplicationCommand(null, UUID.randomUUID(), PROGRAMME, "applicant", List.of()),
                "submit-invalid-3", "reason", UUID.randomUUID(), null));
        assertThrows(AdmissionException.class, () -> service.submit(operator,
                new ApplicationCommand(INSTITUTION, null, PROGRAMME, "applicant", List.of()),
                "submit-invalid-4", "reason", UUID.randomUUID(), null));
        assertThrows(AdmissionException.class, () -> service.submit(operator,
                new ApplicationCommand(INSTITUTION, UUID.randomUUID(), null, "applicant", List.of()),
                "submit-invalid-5", "reason", UUID.randomUUID(), null));
        assertThrows(AdmissionException.class, () -> service.submit(operator,
                new ApplicationCommand(INSTITUTION, UUID.randomUUID(), PROGRAMME, null, List.of()),
                "submit-invalid-6", "reason", UUID.randomUUID(), null));
        assertThrows(AdmissionException.class, () -> service.get(operator, null, UUID.randomUUID(), "reason"));
        assertThrows(AdmissionException.class, () -> service.get(operator, INSTITUTION, UUID.randomUUID(), "reason"));
        assertThrows(AdmissionException.class, () -> service.transition(operator, UUID.randomUUID(), null,
                "transition-invalid", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.transition(operator, null,
                transition(INSTITUTION, "ACCEPT", null, "reason"), "transition-invalid-2", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.transition(operator, UUID.randomUUID(),
                new ApplicationTransitionCommand(null, "ACCEPT", null, "reason"), "transition-invalid-3", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.transition(operator, UUID.randomUUID(),
                new ApplicationTransitionCommand(INSTITUTION, null, null, "reason"), "transition-invalid-4", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.transition(operator, UUID.randomUUID(),
                new ApplicationTransitionCommand(INSTITUTION, "", null, "reason"), "transition-invalid-5", "reason", UUID.randomUUID()));
        AdmissionCycle cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-malformed"),
                "cycle-malformed", "setup", UUID.randomUUID());
        service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-null-correlation"),
                "cycle-null-correlation", "setup", null);
        assertThrows(AdmissionException.class, () -> service.submit(null,
                new ApplicationCommand(INSTITUTION, cycle.cycleId(), PROGRAMME, "anonymous", List.of()),
                "anonymous-submit", "reason", UUID.randomUUID(), null));
        AdmissionCycleCommand placeholderCommand = cycleCommand(INSTITUTION, "placeholder");
        service.createCycle(operator, placeholderCommand, "placeholder-key", "reason", UUID.randomUUID());
        try (Connection connection = dataSource.getConnection();
             var update = connection.prepareStatement("update idempotency_records set result_json = '{}'::jsonb where operation = ? and institution_id = ? and idempotency_key = ?")) {
            update.setString(1, "admissions.create-cycle");
            update.setObject(2, INSTITUTION);
            update.setString(3, "placeholder-key");
            update.executeUpdate();
        }
        assertThrows(AdmissionException.class, () -> service.createCycle(operator, placeholderCommand,
                "placeholder-key", "reason", UUID.randomUUID()));
        AdmissionApplication application = submit(operator, cycle, "applicant-malformed", "submit-malformed");
        assertThrows(AdmissionException.class, () -> service.submit(operator,
                new ApplicationCommand(INSTITUTION, cycle.cycleId(), PROGRAMME, "applicant-invalid-key", List.of()),
                "short", "reason", UUID.randomUUID(), null));
        assertThrows(AdmissionException.class, () -> service.transition(applicant("applicant-malformed", INSTITUTION),
                application.applicationId(), transition(INSTITUTION, "START_REVIEW", null, "no"),
                "transition-self-denied", null, UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.transition(operator, application.applicationId(),
                transition(INSTITUTION, "ACCEPT", null, "accept"), "transition-accept", "accept", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.transition(operator, UUID.randomUUID(),
                transition(INSTITUTION, "ACCEPT", null, "accept"), "transition-missing", "accept", UUID.randomUUID()));
        try (Connection connection = dataSource.getConnection();
             var update = connection.prepareStatement("update admission_cycles set status = 'CLOSED' where cycle_id = ?")) {
            update.setObject(1, cycle.cycleId());
            update.executeUpdate();
        }
        assertThrows(AdmissionException.class, () -> submit(operator, cycle, "closed-applicant", "closed-submit"));
        AdmissionCycle expiredCycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-expired"),
                "cycle-expired", "setup", UUID.randomUUID());
        try (Connection connection = dataSource.getConnection();
             var update = connection.prepareStatement("update admission_cycles set opens_at = now() - interval '2 hours', closes_at = now() - interval '1 hour' where cycle_id = ?")) {
            update.setObject(1, expiredCycle.cycleId());
            update.executeUpdate();
        }
        assertThrows(AdmissionException.class, () -> submit(operator, expiredCycle, "expired-applicant", "expired-submit"));
        assertThrows(AdmissionException.class, () -> service.get(applicant("missing-applicant", INSTITUTION), INSTITUTION,
                UUID.randomUUID(), null));
        assertThrows(AdmissionException.class, () -> service.submit(operator,
                new ApplicationCommand(INSTITUTION, expiredCycle.cycleId(), PROGRAMME, "applicant-null-docs", null),
                "expired-null-docs", "reason", null, ""));
    }

    @Test
    void rejectsDocumentOwnershipAndIdempotencyConflicts() throws Exception {
        Authentication operator = operator(INSTITUTION);
        AdmissionCycle cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-four"),
                "cycle-key-4", "setup", UUID.randomUUID());
        AdmissionCycleCommand changed = cycleCommand(INSTITUTION, "cycle-changed");
        assertThrows(AdmissionException.class, () -> service.createCycle(operator, changed,
                "cycle-key-4", "setup", UUID.randomUUID()));

        UUID wrongTenant = UUID.randomUUID();
        UUID wrongApplicant = UUID.randomUUID();
        UUID quarantined = UUID.randomUUID();
        UUID expired = UUID.randomUUID();
        seedDocument(wrongTenant, OTHER_INSTITUTION, "applicant-6", "CLEAN", Instant.now().plusSeconds(3600));
        seedDocument(wrongApplicant, INSTITUTION, "other-applicant", "CLEAN", Instant.now().plusSeconds(3600));
        seedDocument(quarantined, INSTITUTION, "applicant-6", "QUARANTINED", Instant.now().plusSeconds(3600));
        seedDocument(expired, INSTITUTION, "applicant-6", "CLEAN", Instant.now().minusSeconds(1));
        assertThrows(AdmissionException.class, () -> submitWithDocuments(operator, cycle, "applicant-6", "bad-tenant", List.of(wrongTenant)));
        assertThrows(AdmissionException.class, () -> submitWithDocuments(operator, cycle, "applicant-6", "bad-applicant", List.of(wrongApplicant)));
        assertThrows(AdmissionException.class, () -> submitWithDocuments(operator, cycle, "applicant-6", "bad-scan", List.of(quarantined)));
        assertThrows(AdmissionException.class, () -> submitWithDocuments(operator, cycle, "applicant-6", "expired", List.of(expired)));
        assertThrows(AdmissionException.class, () -> submitWithDocuments(operator, cycle, "applicant-6", "missing", List.of(UUID.randomUUID())));
        assertThrows(AdmissionException.class, () -> submitWithDocuments(operator, cycle, "applicant-6", "duplicate", List.of(wrongTenant, wrongTenant)));
        List<UUID> nullDocument = new ArrayList<>();
        nullDocument.add(null);
        assertThrows(AdmissionException.class, () -> submitWithDocuments(operator, cycle, "applicant-6", "null-document", nullDocument));
        List<UUID> tooManyDocuments = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            tooManyDocuments.add(UUID.randomUUID());
        }
        assertThrows(AdmissionException.class, () -> submitWithDocuments(operator, cycle, "applicant-6", "too-many", tooManyDocuments));
    }

    @Test
    void locksDocumentProjectionSoConcurrentQuarantineCannotPassValidation() throws Exception {
        Authentication operator = operator(INSTITUTION);
        AdmissionCycle cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-lock"),
                "cycle-key-lock", "setup", UUID.randomUUID());
        UUID documentId = UUID.randomUUID();
        seedDocument(documentId, INSTITUTION, "applicant-lock", "CLEAN", Instant.now().plusSeconds(3600));

        try (Connection updater = dataSource.getConnection()) {
            updater.setAutoCommit(false);
            try (var lock = updater.prepareStatement("select document_id from document_references where document_id = ? for update")) {
                lock.setObject(1, documentId);
                try (ResultSet result = lock.executeQuery()) {
                    assertTrue(result.next());
                }
            }
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                Future<AdmissionApplication> submission = executor.submit(() -> submitWithDocuments(operator, cycle,
                        "applicant-lock", "submit-lock", List.of(documentId)));
                try (var quarantine = updater.prepareStatement("update document_references set scan_status = 'QUARANTINED' where document_id = ?")) {
                    quarantine.setObject(1, documentId);
                    quarantine.executeUpdate();
                }
                updater.commit();
                ExecutionException failure = assertThrows(ExecutionException.class,
                        () -> submission.get(5, TimeUnit.SECONDS));
                assertEquals(AdmissionError.ACCESS_DENIED, ((AdmissionException) failure.getCause()).error());
            } finally {
                executor.shutdownNow();
            }
        }
    }

    @Test
    void authorizationFailsClosedForMissingOrStaleAuthority() {
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireOperator(null, INSTITUTION, "reason"));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireOperator(operator(INSTITUTION, false), INSTITUTION, "reason"));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireOperator(operator(OTHER_INSTITUTION), INSTITUTION, "reason"));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireOperator(operator(INSTITUTION), null, "reason"));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireOperator(Authentication.build("operator", List.of("other"),
                Map.of("iss", "issuer", "authorization_projection_fresh", "true")), INSTITUTION, "reason"));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireOperator(superAdmin(null, "MFA_RECENT"), INSTITUTION, null));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireOperator(superAdmin("", "MFA_RECENT"), INSTITUTION, ""));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireOperator(superAdmin("reason", "MFA_STALE"), INSTITUTION, "reason"));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireOperator(Authentication.build("operator", List.of(), Map.of("iss", "issuer")), INSTITUTION, "reason"));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireSelfService(null, INSTITUTION, "applicant"));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireSelfService(Authentication.build("", List.of(), Map.of("iss", "issuer")), INSTITUTION, "applicant"));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireSelfService(Authentication.build("subject", List.of(), Map.of()), INSTITUTION, "applicant"));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireSelfService(Authentication.build("subject", List.of(), Map.of("iss", "")), INSTITUTION, "applicant"));
        Authentication nullSubject = (Authentication) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Authentication.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getName")) {
                        return null;
                    }
                    if (method.getName().equals("getAttributes")) {
                        return Map.of("iss", "issuer");
                    }
                    return List.of();
                });
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireSelfService(nullSubject, INSTITUTION, "applicant"));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireSelfService(applicant("other", INSTITUTION), INSTITUTION, "applicant"));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireSelfService(applicant("applicant", INSTITUTION, false), INSTITUTION, "applicant"));
        assertThrows(AdmissionException.class, () -> AdmissionAuthorization.requireSelfService(applicant("applicant", INSTITUTION), null, "applicant"));
        AdmissionAuthorization.requireOperator(operator(INSTITUTION), INSTITUTION, "reason");
        AdmissionAuthorization.requireOperator(superAdmin("reason", "MFA_RECENT"), INSTITUTION, "reason");
        AdmissionAuthorization.requireSelfService(applicant("applicant", INSTITUTION), INSTITUTION, "applicant");
        AdmissionAuthorization.requireSelfService(applicantWithClaim("subject", "subject", INSTITUTION), INSTITUTION, "applicant");
    }

    @Test
    void controllerMapsGovernedErrorsAndUnexpectedFailures() {
        AdmissionController controller = new AdmissionController(service);
        Authentication operator = operator(INSTITUTION);
        HttpResponse<?> created = controller.createCycle(operator, "controller-cycle", "reason",
                UUID.randomUUID().toString(), cycleCommand(INSTITUTION, "controller"));
        assertEquals(HttpStatus.CREATED, created.getStatus());
        AdmissionCycle controllerCycle = created.getBody(AdmissionCycle.class).orElseThrow();
        AdmissionApplication controllerApplication = submit(operator, controllerCycle, "controller-applicant", "controller-app");
        HttpResponse<?> fetched = controller.get(operator, controllerApplication.applicationId(), "reason",
                UUID.randomUUID().toString());
        assertEquals(HttpStatus.OK, fetched.getStatus());
        HttpResponse<?> invalid = controller.createCycle(operator(INSTITUTION), "controller-invalid", "reason",
                "not-a-uuid", null);
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, invalid.getStatus());
        HttpResponse<?> denied = controller.get(Authentication.build("operator", List.of("institution-operator"),
                Map.of("iss", "issuer")), UUID.randomUUID(), null, null);
        assertEquals(HttpStatus.FORBIDDEN, denied.getStatus());
        HttpResponse<?> malformedTenant = controller.get(Authentication.build("operator", List.of("institution-operator"),
                Map.of("iss", "issuer", "institution_id", "bad")), UUID.randomUUID(), null, null);
        assertEquals(HttpStatus.FORBIDDEN, malformedTenant.getStatus());
        HttpResponse<?> invalidSubmit = controller.submit(operator(INSTITUTION), "controller-submit", "reason",
                UUID.randomUUID().toString(), null, null);
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, invalidSubmit.getStatus());
        HttpResponse<?> invalidTransition = controller.transition(operator(INSTITUTION), UUID.randomUUID(),
                "controller-transition", "reason", UUID.randomUUID().toString(), null);
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, invalidTransition.getStatus());
        HttpResponse<?> invalidEnrolment = controller.enrol(operator, "controller-enrolment", "reason",
                UUID.randomUUID().toString(), null);
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, invalidEnrolment.getStatus());
        Authentication exploding = (Authentication) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Authentication.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getAttributes")) {
                        throw new IllegalStateException("synthetic failure");
                    }
                    if (method.getName().equals("getName")) {
                        return "operator";
                    }
                    return method.getDefaultValue();
                });
        HttpResponse<?> unexpected = controller.get(exploding, UUID.randomUUID(), null, null);
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, unexpected.getStatus());
    }

    @Test
    void validatesEventEnvelopeAndValueRecords() {
        Map<String, Object> event = validEvent();
        AdmissionService.validateApplicationSubmittedEvent(event);
        Map<String, Object> invalidTraceparent = validEvent();
        invalidTraceparent.put("traceparent", "not-valid");
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(invalidTraceparent));
        Map<String, Object> invalidData = validEvent();
        Map<String, Object> invalidDataFields = new LinkedHashMap<>();
        invalidDataFields.put("applicationId", UUID.randomUUID());
        invalidDataFields.put("institutionId", UUID.randomUUID());
        invalidDataFields.put("cycleId", UUID.randomUUID());
        invalidDataFields.put("programmeId", UUID.randomUUID());
        invalidDataFields.put("extra", "field");
        invalidData.put("data", invalidDataFields);
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(invalidData));
        Map<String, Object> extraApplicationEnvelope = validEvent();
        extraApplicationEnvelope.put("unexpected", "field");
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(extraApplicationEnvelope));
        assertInvalidEvent("specversion", "2.0");
        assertInvalidEvent("type", "wrong.type");
        assertInvalidEvent("source", "wrong-source");
        assertInvalidEvent("id", "not-a-uuid");
        assertInvalidEvent("time", "not-an-instant");
        assertInvalidEvent("aggregateId", "not-a-uuid");
        assertInvalidEvent("institutionId", "not-a-uuid");
        assertInvalidEvent("actorId", 42);
        assertInvalidEvent("actorId", "");
        assertInvalidEvent("correlationId", "not-a-uuid");
        assertInvalidEvent("causationId", "not-a-uuid");
        assertInvalidEvent("schemaVersion", "v2");
        assertInvalidEvent("datacontenttype", "text/plain");
        assertInvalidEvent("dataschema", "wrong-schema");
        assertInvalidEvent("subject", "wrong-subject");
        Map<String, Object> missingPrivacy = validEvent();
        missingPrivacy.put("privacy", Map.of("purpose", "admissions"));
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(missingPrivacy));
        assertInvalidEvent("privacy", "not-a-map");
        assertInvalidEvent("data", "not-a-map");

        Instant now = Instant.now();
        AdmissionCycleCommand cycleCommand = new AdmissionCycleCommand(INSTITUTION, "name", now, now.plusSeconds(10));
        AdmissionCycle cycle = new AdmissionCycle(UUID.randomUUID(), INSTITUTION, "name", now, now.plusSeconds(10), "OPEN");
        ApplicationCommand applicationCommand = new ApplicationCommand(INSTITUTION, cycle.cycleId(), PROGRAMME, "applicant", List.of());
        ApplicationTransitionCommand transition = new ApplicationTransitionCommand(INSTITUTION, "ACCEPT", List.of(), "reason");
        AdmissionApplication application = new AdmissionApplication(UUID.randomUUID(), INSTITUTION, cycle.cycleId(), PROGRAMME,
                "SUBMITTED", List.of(), now, now);
        assertEquals(INSTITUTION, cycleCommand.institutionId());
        assertEquals("OPEN", cycle.status());
        assertEquals("applicant", applicationCommand.applicantReference());
        assertEquals("ACCEPT", transition.action());
        assertEquals("SUBMITTED", application.state());
        assertNotNull(new AdmissionException(AdmissionError.UNEXPECTED).error());
    }

    @Test
    void mapsCorruptStoredApplicationJsonToDatabaseUnavailable() throws Exception {
        Authentication operator = operator(INSTITUTION);
        AdmissionCycle cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-corrupt"),
                "cycle-corrupt", "setup", UUID.randomUUID());
        AdmissionApplication application = submit(operator, cycle, "corrupt-applicant", "submit-corrupt");
        try (Connection connection = dataSource.getConnection();
             var update = connection.prepareStatement("update applications set requested_items = '42'::jsonb where application_id = ?")) {
            update.setObject(1, application.applicationId());
            update.executeUpdate();
        }
        assertThrows(AdmissionException.class, () -> service.get(operator, INSTITUTION, application.applicationId(), "reason"));
    }

    @Test
    void enrolsAcceptedApplicationExactlyOnceWithStableStudentAndEvent() throws Exception {
        Authentication operator = operator(INSTITUTION);
        AdmissionCycle cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-enrol"),
                "cycle-enrol", "setup", UUID.randomUUID());
        AdmissionApplication application = submit(operator, cycle, "enrol-applicant", "submit-enrol");
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        service.transition(operator, application.applicationId(), transition(INSTITUTION, "START_REVIEW", null, "verified"),
                "review-enrol", "verified", UUID.randomUUID(), traceparent);
        service.transition(operator, application.applicationId(), transition(INSTITUTION, "OFFER", null, "offer"),
                "offer-enrol", "offer", UUID.randomUUID());
        service.transition(operator, application.applicationId(), transition(INSTITUTION, "ACCEPT", null, "accept"),
                "accept-enrol", "accept", UUID.randomUUID());

        EnrolmentCommand command = new EnrolmentCommand(application.applicationId(), INSTITUTION, INSTITUTION, INSTITUTION);
        Enrolment first = service.enrol(operator, command, "enrol-key", "enrol applicant", UUID.randomUUID(), traceparent);
        assertEquals("ENROLLED", first.status());
        assertEquals(first, service.enrol(operator, command, "enrol-key", "enrol applicant", UUID.randomUUID()));
        assertEquals(first, service.enrol(operator, command, "enrol-key-second", "enrol applicant", UUID.randomUUID()));
        AdmissionApplication withdrawn = service.transition(operator, application.applicationId(),
                transition(INSTITUTION, "WITHDRAW", null, "withdraw after enrolment"),
                "withdraw-after-enrolment", "withdraw after enrolment", UUID.randomUUID());
        assertEquals("WITHDRAWN", withdrawn.state());
        assertEquals(first, service.enrol(operator, command, "enrol-key", "enrol applicant", UUID.randomUUID()));
        HttpResponse<?> controllerResult = new AdmissionController(service).enrol(operator, "enrol-key",
                "enrol applicant", UUID.randomUUID().toString(), command);
        assertEquals(HttpStatus.CREATED, controllerResult.getStatus());

        try (Connection connection = dataSource.getConnection();
             var students = connection.prepareStatement("select count(*) from students where source_application_id = ?");
             var links = connection.prepareStatement("select count(*) from application_student_links where application_id = ?");
             var enrolments = connection.prepareStatement("select count(*) from enrolments where application_id = ?");
             var events = connection.prepareStatement("select count(*), min(payload::text), min(traceparent) from outbox_events where topic = 'student.enrolled.v1' and event_key = ?");
             var audit = connection.prepareStatement("select traceparent from audit_records where action = 'admissions.transition-application' and target_id = ? order by created_at limit 1")) {
            students.setObject(1, application.applicationId());
            links.setObject(1, application.applicationId());
            enrolments.setObject(1, application.applicationId());
            events.setString(1, first.studentId().toString());
            audit.setObject(1, application.applicationId());
            try (ResultSet result = students.executeQuery()) {
                assertTrue(result.next());
                assertEquals(1, result.getInt(1));
            }
            try (ResultSet result = links.executeQuery()) {
                assertTrue(result.next());
                assertEquals(1, result.getInt(1));
            }
            try (ResultSet result = enrolments.executeQuery()) {
                assertTrue(result.next());
                assertEquals(1, result.getInt(1));
            }
            try (ResultSet result = events.executeQuery()) {
                assertTrue(result.next());
                assertEquals(1, result.getInt(1));
                assertTrue(result.getString(2).contains("student.enrolled"));
                assertTrue(result.getString(2).contains(first.studentId().toString()));
                assertTrue(result.getString(2).contains(traceparent));
                assertEquals(first.enrolledAt(),
                        Instant.parse(new ObjectMapper().readTree(result.getString(2)).get("time").textValue()));
                assertEquals(traceparent, result.getString(3));
                assertFalse(result.getString(2).contains("enrol-applicant"));
            }
            try (ResultSet result = audit.executeQuery()) {
                assertTrue(result.next());
                assertEquals(traceparent, result.getString(1));
            }
        }
        assertThrows(AdmissionException.class, () -> service.enrol(operator,
                new EnrolmentCommand(UUID.randomUUID(), INSTITUTION, INSTITUTION, INSTITUTION),
                "enrol-key", "enrol applicant", UUID.randomUUID()));
        try (Connection connection = dataSource.getConnection();
             var update = connection.prepareStatement(
                     "update idempotency_records set result_json = '{}'::jsonb where operation = ? and institution_id = ? and idempotency_key = ?")) {
            update.setString(1, "admissions.enrol");
            update.setObject(2, INSTITUTION);
            update.setString(3, "enrol-key-second");
            update.executeUpdate();
        }
        assertThrows(AdmissionException.class, () -> service.enrol(operator, command, "enrol-key-second",
                "enrol applicant", UUID.randomUUID()));
    }

    @Test
    void enrolmentRequiresAcceptedApplicationAndScopedFreshAuthority() {
        Authentication operator = operator(INSTITUTION);
        AdmissionCycle cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-enrol-denied"),
                "cycle-enrol-denied", "setup", UUID.randomUUID());
        AdmissionApplication application = submit(operator, cycle, "not-accepted", "submit-not-accepted");
        EnrolmentCommand command = new EnrolmentCommand(application.applicationId(), INSTITUTION, INSTITUTION, INSTITUTION);
        assertThrows(AdmissionException.class, () -> service.enrol(operator, null, "enrol-null-command", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.enrol(operator,
                new EnrolmentCommand(null, INSTITUTION, INSTITUTION, INSTITUTION), "enrol-null-application", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.enrol(operator,
                new EnrolmentCommand(application.applicationId(), null, INSTITUTION, INSTITUTION), "enrol-null-institution", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.enrol(operator,
                new EnrolmentCommand(application.applicationId(), INSTITUTION, null, INSTITUTION), "enrol-null-operating", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.enrol(operator,
                new EnrolmentCommand(application.applicationId(), INSTITUTION, INSTITUTION, null), "enrol-null-awarding", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.enrol(operator, command, "enrol-not-accepted", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.enrol(operator(INSTITUTION, false), command,
                "enrol-stale", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.enrol(operator(OTHER_INSTITUTION), command,
                "enrol-cross-tenant", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.enrol(operator, command, "enrol-no-correlation", "reason", null));
        assertThrows(AdmissionException.class, () -> service.enrol(operator, command, "short", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.enrol(operator,
                new EnrolmentCommand(application.applicationId(), OTHER_INSTITUTION, INSTITUTION, INSTITUTION),
                "enrol-wrong-tenant", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.enrol(operator,
                new EnrolmentCommand(application.applicationId(), INSTITUTION, OTHER_INSTITUTION, INSTITUTION),
                "enrol-wrong-operating", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.enrol(operator,
                new EnrolmentCommand(application.applicationId(), INSTITUTION, INSTITUTION, OTHER_INSTITUTION),
                "enrol-wrong-awarding", "reason", UUID.randomUUID()));
        assertThrows(AdmissionException.class, () -> service.enrol(null, command, "enrol-no-auth", "reason", UUID.randomUUID()));
    }

    @Test
    void validatesStudentEnrolledEventEnvelope() {
        Map<String, Object> event = validEnrolledEvent();
        AdmissionService.validateStudentEnrolledEvent(event);
        assertInvalidEnrolledEvent("specversion", "2.0");
        assertInvalidEnrolledEvent("type", "wrong");
        assertInvalidEnrolledEvent("source", "wrong");
        assertInvalidEnrolledEvent("id", "not-uuid");
        assertInvalidEnrolledEvent("time", "not-time");
        assertInvalidEnrolledEvent("aggregateId", "not-uuid");
        assertInvalidEnrolledEvent("institutionId", "not-uuid");
        assertInvalidEnrolledEvent("actorId", "");
        assertInvalidEnrolledEvent("correlationId", "not-uuid");
        assertInvalidEnrolledEvent("causationId", "not-uuid");
        assertInvalidEnrolledEvent("schemaVersion", "v2");
        assertInvalidEnrolledEvent("datacontenttype", "text/plain");
        assertInvalidEnrolledEvent("dataschema", "wrong");
        assertInvalidEnrolledEvent("subject", "student/not-a-uuid");
        assertInvalidEnrolledEvent("subject", 42);
        assertInvalidEnrolledEvent("privacy", "not-map");
        assertInvalidEnrolledEvent("data", "not-map");
        Map<String, Object> missingPrivacy = validEnrolledEvent();
        missingPrivacy.put("privacy", Map.of("purpose", "academic-administration"));
        assertThrows(AdmissionException.class, () -> AdmissionService.validateStudentEnrolledEvent(missingPrivacy));
        Map<String, Object> extraData = validEnrolledEvent();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("studentId", UUID.randomUUID());
        data.put("institutionId", UUID.randomUUID());
        data.put("applicationId", UUID.randomUUID());
        data.put("enrolmentId", UUID.randomUUID());
        data.put("linkageId", UUID.randomUUID());
        data.put("operatingInstitutionId", UUID.randomUUID());
        data.put("awardingInstitutionId", UUID.randomUUID());
        data.put("extra", "field");
        extraData.put("data", data);
        assertThrows(AdmissionException.class, () -> AdmissionService.validateStudentEnrolledEvent(extraData));
        Map<String, Object> invalidValueData = validEnrolledEvent();
        Map<String, Object> stringData = new LinkedHashMap<>();
        stringData.put("studentId", "not-uuid");
        stringData.put("institutionId", "not-uuid");
        stringData.put("applicationId", "not-uuid");
        stringData.put("enrolmentId", "not-uuid");
        stringData.put("linkageId", "not-uuid");
        stringData.put("operatingInstitutionId", "not-uuid");
        stringData.put("awardingInstitutionId", "not-uuid");
        invalidValueData.put("data", stringData);
        assertThrows(AdmissionException.class, () -> AdmissionService.validateStudentEnrolledEvent(invalidValueData));
        Map<String, Object> extraEnrolledEnvelope = validEnrolledEvent();
        extraEnrolledEnvelope.put("unexpected", "field");
        assertThrows(AdmissionException.class, () -> AdmissionService.validateStudentEnrolledEvent(extraEnrolledEnvelope));
    }

    private static void assertInvalidEvent(String key, Object value) {
        Map<String, Object> event = validEvent();
        event.put(key, value);
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(event));
    }

    private static void assertInvalidEnrolledEvent(String key, Object value) {
        Map<String, Object> event = validEnrolledEvent();
        event.put(key, value);
        assertThrows(AdmissionException.class, () -> AdmissionService.validateStudentEnrolledEvent(event));
    }

    private static AdmissionApplication submit(Authentication operator, AdmissionCycle cycle, String applicant, String key) {
        return submitWithDocuments(operator, cycle, applicant, key, List.of());
    }

    private static AdmissionApplication submitWithDocuments(Authentication operator, AdmissionCycle cycle, String applicant,
                                                            String key, List<UUID> documents) {
        return service.submit(operator, new ApplicationCommand(INSTITUTION, cycle.cycleId(), PROGRAMME, applicant, documents),
                key, "submit", UUID.randomUUID(), null);
    }

    private static AdmissionCycleCommand cycleCommand(UUID institutionId, String name) {
        Instant now = Instant.now();
        return new AdmissionCycleCommand(institutionId, name, now.minusSeconds(60), now.plusSeconds(3600));
    }

    private static ApplicationTransitionCommand transition(UUID institutionId, String action, List<String> items, String reason) {
        return new ApplicationTransitionCommand(institutionId, action, items, reason);
    }

    private static Authentication operator(UUID institutionId) {
        return operator(institutionId, true);
    }

    private static Authentication operator(UUID institutionId, boolean fresh) {
        return Authentication.build("operator-" + institutionId, List.of("institution-operator"),
                Map.of("iss", "https://issuer.example", "institution_id", institutionId.toString(),
                        "authorization_projection_fresh", Boolean.toString(fresh)));
    }

    private static Authentication superAdmin(String reason, String mfa) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("iss", "https://issuer.example");
        attributes.put("authorization_projection_fresh", "true");
        attributes.put("mfa_assurance", mfa);
        return Authentication.build("admin", List.of("platform-super-admin"), attributes);
    }

    private static Authentication applicant(String reference, UUID institutionId) {
        return applicant(reference, institutionId, true);
    }

    private static Authentication applicant(String reference, UUID institutionId, boolean verified) {
        return Authentication.build(reference, List.of("applicant"), Map.of("iss", "https://issuer.example",
                "institution_id", institutionId.toString(), "verified_self_service", Boolean.toString(verified)));
    }

    private static Authentication applicantWithClaim(String subject, String reference, UUID institutionId) {
        return Authentication.build(subject, List.of("applicant"), Map.of("iss", "https://issuer.example",
                "institution_id", institutionId.toString(), "verified_self_service", "true",
                "applicant_reference", reference));
    }

    private static void seedDocument(UUID documentId, UUID institutionId, String applicantReference, String scanStatus,
                                     Instant expiresAt) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("insert into document_references(document_id, institution_id, applicant_reference, scan_status, expires_at) values (?, ?, ?, ?, ?)")) {
            statement.setObject(1, documentId);
            statement.setObject(2, institutionId);
            statement.setString(3, applicantReference);
            statement.setString(4, scanStatus);
            statement.setTimestamp(5, Timestamp.from(expiresAt));
            statement.executeUpdate();
        }
    }

    private static Map<String, Object> validEvent() {
        UUID application = UUID.randomUUID();
        UUID institution = UUID.randomUUID();
        Map<String, Object> privacy = new LinkedHashMap<>();
        privacy.put("purpose", "admissions");
        privacy.put("jurisdiction", "IN_DPDP");
        privacy.put("legalBasis", "requested-service");
        privacy.put("noticeVersion", "v1");
        privacy.put("retentionClass", "admissions-active");
        privacy.put("institutionId", institution);
        privacy.put("installationRegion", "IN");
        privacy.put("dataSubjectRef", "applicant");
        privacy.put("processingRestriction", "NONE");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("applicationId", application);
        data.put("institutionId", institution);
        data.put("cycleId", UUID.randomUUID());
        data.put("programmeId", UUID.randomUUID());
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("specversion", "1.0");
        event.put("id", UUID.randomUUID());
        event.put("type", "student.application.submitted");
        event.put("source", "admissions-student-service");
        event.put("time", Instant.now());
        event.put("subject", "application/" + application);
        event.put("schemaVersion", "v1");
        event.put("aggregateId", application);
        event.put("institutionId", institution);
        event.put("actorId", "operator");
        event.put("correlationId", UUID.randomUUID());
        event.put("causationId", UUID.randomUUID());
        event.put("datacontenttype", "application/json");
        event.put("dataschema", "https://contracts.placementportal.local/json-schema/v1/application-submitted-event.schema.json");
        event.put("privacy", privacy);
        event.put("data", data);
        return event;
    }

    private static Map<String, Object> validEnrolledEvent() {
        UUID student = UUID.randomUUID();
        UUID institution = UUID.randomUUID();
        Map<String, Object> privacy = new LinkedHashMap<>();
        privacy.put("purpose", "academic-administration");
        privacy.put("jurisdiction", "IN_DPDP");
        privacy.put("legalBasis", "requested-service");
        privacy.put("noticeVersion", "v1");
        privacy.put("retentionClass", "academic-statutory");
        privacy.put("institutionId", institution);
        privacy.put("installationRegion", "IN");
        privacy.put("dataSubjectRef", "student:" + student);
        privacy.put("processingRestriction", "NONE");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("studentId", student);
        data.put("institutionId", institution);
        data.put("applicationId", UUID.randomUUID());
        data.put("enrolmentId", UUID.randomUUID());
        data.put("linkageId", UUID.randomUUID());
        data.put("operatingInstitutionId", institution);
        data.put("awardingInstitutionId", institution);
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("specversion", "1.0");
        event.put("id", UUID.randomUUID());
        event.put("type", "student.enrolled");
        event.put("source", "admissions-student-service");
        event.put("time", Instant.now());
        event.put("subject", "student/" + student);
        event.put("schemaVersion", "v1");
        event.put("aggregateId", student);
        event.put("institutionId", institution);
        event.put("actorId", "operator");
        event.put("correlationId", UUID.randomUUID());
        event.put("causationId", UUID.randomUUID());
        event.put("datacontenttype", "application/json");
        event.put("dataschema", "https://contracts.placementportal.local/json-schema/v1/student-enrolled-event.schema.json");
        event.put("privacy", privacy);
        event.put("data", data);
        return event;
    }
}
