package com.subhrodip.placementportal.audit.privacy;

import io.micronaut.security.authentication.Authentication;
import io.micronaut.http.HttpStatus;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PrivacyRuntimePostgresTest {
    @Test
    void persistsScopedRequestsAndRejectsChangedIntent() throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load().migrate();
            PGSimpleDataSource dataSource = new PGSimpleDataSource();
            dataSource.setURL(postgres.getJdbcUrl());
            dataSource.setUser(postgres.getUsername());
            dataSource.setPassword(postgres.getPassword());
            UUID firstInstitution = UUID.randomUUID();
            UUID secondInstitution = UUID.randomUUID();
            seedPolicy(dataSource, firstInstitution);
            seedPolicy(dataSource, secondInstitution);

            PrivacyRuntimeService service = new PrivacyRuntimeService(dataSource, Clock.systemUTC(), "keycloak",
                    new InMemoryPrivateArtifactStore());
            UUID firstChallenge = UUID.randomUUID();
            Authentication firstSubject = subject("subject-one", firstInstitution, firstChallenge);
            UUID verification = service.verify(new PrivacyDtos.VerificationCommand(firstInstitution, firstChallenge),
                    "verification-key-1", firstSubject, UUID.randomUUID()).verificationId();
            var first = service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(firstInstitution, verification), "shared-key-1", firstSubject, UUID.randomUUID());
            assertEquals("ACCESS", service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(firstInstitution, verification, "ACCESS"), "typed-access-key",
                    firstSubject, UUID.randomUUID()).type());
            var duplicate = service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(firstInstitution, verification), "shared-key-1", firstSubject, UUID.randomUUID());
            assertEquals(first.requestId(), duplicate.requestId());
            UUID alternateChallenge = UUID.randomUUID();
            UUID alternateVerification = service.verify(new PrivacyDtos.VerificationCommand(firstInstitution,
                    alternateChallenge), "verification-key-alt", subject("subject-one", firstInstitution,
                    alternateChallenge), UUID.randomUUID()).verificationId();
            assertStatus(HttpStatus.CONFLICT, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(firstInstitution, alternateVerification), "shared-key-1", firstSubject,
                    UUID.randomUUID()));
            assertEquals(first.requestId(), new PrivacyRuntimeService(dataSource, Clock.systemUTC(), "keycloak")
                    .status(first.requestId(), firstSubject, UUID.randomUUID()).requestId());
            assertEquals(first.requestId(), service.status(first.requestId(), admin(firstInstitution), UUID.randomUUID()).requestId());
            assertStatus(HttpStatus.NOT_FOUND, () -> service.status(first.requestId(),
                    adminWithoutMfa(firstInstitution), UUID.randomUUID()));
            assertStatus(HttpStatus.NOT_FOUND, () -> service.status(first.requestId(), admin(), UUID.randomUUID()));
            Authentication wrongInstitutionSubject = subject("subject-one", secondInstitution, firstChallenge);
            assertStatus(HttpStatus.NOT_FOUND, () -> service.status(first.requestId(), wrongInstitutionSubject,
                    UUID.randomUUID()));
            assertStatus(HttpStatus.NOT_FOUND, () -> service.status(first.requestId(),
                    subject("different-subject", firstInstitution, firstChallenge), UUID.randomUUID()));
            assertStatus(HttpStatus.NOT_FOUND, () -> service.decide(first.requestId(), true,
                    new PrivacyDtos.AdminCommand(secondInstitution), admin(), "review", UUID.randomUUID(),
                    "wrong-institution-decision"));

            assertThrows(PrivacyRuntimeException.class, () -> service.submit(PrivacyOperations.RequestType.PORTABILITY,
                    new PrivacyDtos.RequestCommand(firstInstitution, UUID.randomUUID()), "shared-key-1", firstSubject, UUID.randomUUID()));

            UUID secondChallenge = UUID.randomUUID();
            Authentication secondSubject = subject("subject-one", secondInstitution, secondChallenge);
            UUID secondVerification = service.verify(
                    new PrivacyDtos.VerificationCommand(secondInstitution, secondChallenge),
                    "verification-key-2", secondSubject, UUID.randomUUID()).verificationId();
            var independent = service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(secondInstitution, secondVerification), "shared-key-1", secondSubject,
                    UUID.randomUUID());
            assertNotEquals(first.requestId(), independent.requestId());
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService executor = Executors.newFixedThreadPool(2);
            try {
                Future<PrivacyDtos.RequestView> racingFirst = executor.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return service.submit(PrivacyOperations.RequestType.ACCESS,
                            new PrivacyDtos.RequestCommand(secondInstitution, secondVerification), "racing-key",
                            secondSubject, UUID.randomUUID());
                });
                Future<PrivacyDtos.RequestView> racingSecond = executor.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    return service.submit(PrivacyOperations.RequestType.ACCESS,
                            new PrivacyDtos.RequestCommand(secondInstitution, secondVerification), "racing-key",
                            secondSubject, UUID.randomUUID());
                });
                start.countDown();
                assertEquals(racingFirst.get(10, TimeUnit.SECONDS).requestId(),
                        racingSecond.get(10, TimeUnit.SECONDS).requestId());
            } finally {
                executor.shutdownNow();
            }
        }
    }

    @Test
    void legalHoldBlocksErasureAndExpiredArtifactsAreUnavailable() throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load().migrate();
            PGSimpleDataSource dataSource = new PGSimpleDataSource();
            dataSource.setURL(postgres.getJdbcUrl());
            dataSource.setUser(postgres.getUsername());
            dataSource.setPassword(postgres.getPassword());
            UUID institution = UUID.randomUUID();
            seedPolicy(dataSource, institution);
            PrivacyRuntimeService service = new PrivacyRuntimeService(dataSource, Clock.systemUTC(), "keycloak",
                    new InMemoryPrivateArtifactStore());
            UUID holdChallenge = UUID.randomUUID();
            Authentication subject = subject("subject-hold", institution, holdChallenge);
            Authentication admin = admin();
            UUID verification = service.verify(new PrivacyDtos.VerificationCommand(institution, holdChallenge),
                    "hold-verification", subject, UUID.randomUUID()).verificationId();
            service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution,
                            Map.of("subjectRef", "subject-hold", "reason", "litigation")),
                    admin, "legal review", "hold-key-1", UUID.randomUUID());
            assertEquals("COMPLETED", service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution,
                            Map.of("institutionId", institution.toString(), "subjectRef", "subject-hold-match",
                                    "reason", "litigation")),
                    admin, "legal review", "hold-key-match", UUID.randomUUID()).status());
            assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution,
                            Map.of("institutionId", UUID.randomUUID().toString(), "subjectRef", "subject-hold-mismatch",
                                    "reason", "litigation")),
                    admin, "legal review", "hold-key-mismatch", UUID.randomUUID()));
            PrivacyRuntimeException hold = assertThrows(PrivacyRuntimeException.class, () -> service.submit(
                    PrivacyOperations.RequestType.ERASURE,
                    new PrivacyDtos.RequestCommand(institution, verification), "erase-key-1", subject,
                    UUID.randomUUID()));
            assertEquals(HttpStatus.CONFLICT, hold.status());

            UUID expiryChallenge = UUID.randomUUID();
            Authentication expirySubject = subject("subject-hold", institution, expiryChallenge);
            UUID secondVerification = service.verify(new PrivacyDtos.VerificationCommand(institution, expiryChallenge),
                    "expiry-verification", expirySubject, UUID.randomUUID()).verificationId();
            var request = service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(institution, secondVerification), "access-key-1", expirySubject,
                    UUID.randomUUID());
            service.decide(request.requestId(), true, new PrivacyDtos.AdminCommand(institution), admin,
                    "privacy review", UUID.randomUUID(), "approve-key-1");
            var artifact = service.export(request.requestId(), new PrivacyDtos.ExportCommand(institution, "JSON"), admin,
                    "privacy export", "export-key-1", UUID.randomUUID());
            String json = new String(service.download(request.requestId(), artifact.artifactId(),
                    artifact.downloadCapability(), expirySubject, UUID.randomUUID()), StandardCharsets.UTF_8);
            assertTrue(json.contains("\"requestId\":\"" + request.requestId() + "\""));
            assertEquals(artifact.artifactId(), service.export(request.requestId(),
                    new PrivacyDtos.ExportCommand(institution, "JSON"), admin, "privacy export", "export-key-2",
                    UUID.randomUUID()).artifactId());
            assertStatus(HttpStatus.NOT_FOUND, () -> service.export(request.requestId(),
                    new PrivacyDtos.ExportCommand(UUID.randomUUID(), "JSON"), admin, "privacy export", "export-wrong-scope",
                    UUID.randomUUID()));
            assertStatus(HttpStatus.GONE, () -> service.download(request.requestId(), artifact.artifactId(),
                    "wrong-capability", expirySubject, UUID.randomUUID()));
            assertStatus(HttpStatus.GONE, () -> service.download(request.requestId(), artifact.artifactId(),
                    null, expirySubject, UUID.randomUUID()));
            assertStatus(HttpStatus.GONE, () -> service.download(request.requestId(), artifact.artifactId(),
                    artifact.downloadCapability(), adminWithoutMfa(institution), UUID.randomUUID()));
            assertTrue(service.download(request.requestId(), artifact.artifactId(), artifact.downloadCapability(),
                    admin(institution), UUID.randomUUID()).length > 0);
            assertStatus(HttpStatus.NOT_FOUND, () -> service.download(request.requestId(), UUID.randomUUID(),
                    artifact.downloadCapability(), expirySubject, UUID.randomUUID()));
            assertStatus(HttpStatus.GONE, () -> service.download(request.requestId(), artifact.artifactId(),
                    artifact.downloadCapability(), subject("different-subject", institution, expiryChallenge),
                    UUID.randomUUID()));
            Authentication wrongInstitutionSubject = subject("subject-hold", UUID.randomUUID(), expiryChallenge);
            assertStatus(HttpStatus.GONE, () -> service.download(request.requestId(), artifact.artifactId(),
                    artifact.downloadCapability(), wrongInstitutionSubject, UUID.randomUUID()));
            UUID csvChallenge = UUID.randomUUID();
            Authentication csvSubject = subject("subject-hold", institution, csvChallenge);
            UUID csvVerification = service.verify(new PrivacyDtos.VerificationCommand(institution, csvChallenge),
                    "csv-verification", csvSubject, UUID.randomUUID()).verificationId();
            var csvRequest = service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(institution, csvVerification), "csv-request", csvSubject,
                    UUID.randomUUID());
            service.decide(csvRequest.requestId(), true, new PrivacyDtos.AdminCommand(institution), admin,
                    "privacy review", UUID.randomUUID(), "csv-approve");
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "update privacy_requests set status = 'IN_PROGRESS' where request_id = ?")) {
                statement.setObject(1, csvRequest.requestId());
                statement.executeUpdate();
            }
            var csvArtifact = service.export(csvRequest.requestId(),
                    new PrivacyDtos.ExportCommand(institution, "CSV"), admin, "privacy export", "csv-export",
                    UUID.randomUUID());
            String csv = new String(service.download(csvRequest.requestId(), csvArtifact.artifactId(),
                    csvArtifact.downloadCapability(), csvSubject, UUID.randomUUID()), StandardCharsets.UTF_8);
            assertTrue(csv.startsWith("requestId,institutionId,subjectRef,type,status,artifactId,expiresAt"));
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "update privacy_artifacts set expires_at = ? where artifact_id = ?")) {
                statement.setTimestamp(1, Timestamp.from(Instant.now().minusSeconds(1)));
                statement.setObject(2, artifact.artifactId());
                statement.executeUpdate();
            }
            PrivacyRuntimeException expired = assertThrows(PrivacyRuntimeException.class, () -> service.download(
                    request.requestId(), artifact.artifactId(), artifact.downloadCapability(), expirySubject,
                    UUID.randomUUID()));
            assertEquals(HttpStatus.GONE, expired.status());
        }
    }

    @Test
    void approvesErasureAndExercisesGovernanceRecordValidation() throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load().migrate();
            PGSimpleDataSource dataSource = new PGSimpleDataSource();
            dataSource.setURL(postgres.getJdbcUrl());
            dataSource.setUser(postgres.getUsername());
            dataSource.setPassword(postgres.getPassword());
            UUID institution = UUID.randomUUID();
            seedPolicy(dataSource, institution);
            PrivacyRuntimeService service = new PrivacyRuntimeService(dataSource, Clock.systemUTC(), "keycloak",
                    new InMemoryPrivateArtifactStore());
            UUID challenge = UUID.randomUUID();
            Authentication subject = subject("subject-erasure", institution, challenge);
            Authentication admin = admin(institution);
            UUID verification = service.verify(new PrivacyDtos.VerificationCommand(institution, challenge),
                    "erasure-verification", subject, UUID.randomUUID()).verificationId();
            var request = service.submit(PrivacyOperations.RequestType.ERASURE,
                    new PrivacyDtos.RequestCommand(institution, verification), "erasure-request", subject,
                    UUID.randomUUID());
            var approved = service.decide(request.requestId(), true, new PrivacyDtos.AdminCommand(institution), admin,
                    "erasure approval", UUID.randomUUID(), "erasure-approval");
            assertEquals("APPROVED", approved.status());
            var duplicateArtifact = service.export(request.requestId(), new PrivacyDtos.ExportCommand(institution, "JSON"),
                    admin, "export", "duplicate-artifact", UUID.randomUUID());
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement("delete from privacy_artifacts where artifact_id = ?")) {
                statement.setObject(1, duplicateArtifact.artifactId());
                statement.executeUpdate();
            }
            assertNull(service.export(request.requestId(),
                    new PrivacyDtos.ExportCommand(institution, "JSON"), admin, "export", "duplicate-artifact",
                    UUID.randomUUID()));
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "select count(*) from privacy_tombstones where request_id = ?")) {
                statement.setObject(1, request.requestId());
                try (var result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals(1, result.getLong(1));
                }
            }
            var heldRequest = service.submit(PrivacyOperations.RequestType.ERASURE,
                    new PrivacyDtos.RequestCommand(institution, verification), "held-erasure-request", subject,
                    UUID.randomUUID());
            service.governance("privacy-holds", new PrivacyDtos.GovernanceCommand(institution,
                    Map.of("subjectRef", "subject-erasure", "reason", "litigation")), admin, "review",
                    "held-erasure-hold", UUID.randomUUID());
            assertStatus(HttpStatus.CONFLICT, () -> service.decide(heldRequest.requestId(), true,
                    new PrivacyDtos.AdminCommand(institution), admin, "erasure approval", UUID.randomUUID(),
                    "held-erasure-approval"));
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution, null), admin, "review", "bad-hold-1",
                    UUID.randomUUID()));
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution, "not-a-record"), admin, "review", "bad-hold-2",
                    UUID.randomUUID()));
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution, Map.of("subjectRef", "subject-erasure")), admin,
                    "review", "bad-hold-3", UUID.randomUUID()));
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution, Map.of("subjectRef", "subject-erasure", "reason", "x".repeat(501))),
                    admin, "review", "bad-hold-4", UUID.randomUUID()));
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution, Map.of("subjectRef", "x".repeat(129), "reason", "reason")),
                    admin, "review", "bad-hold-5", UUID.randomUUID()));
            Map<String, Object> nullSubjectHold = new HashMap<>();
            nullSubjectHold.put("subjectRef", null);
            nullSubjectHold.put("reason", "reason");
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution, nullSubjectHold), admin, "review", "bad-hold-6",
                    UUID.randomUUID()));
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-policies",
                    new PrivacyDtos.GovernanceCommand(institution, "not-a-policy"), admin, "review", "bad-policy-1",
                    UUID.randomUUID()));
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-policies",
                    new PrivacyDtos.GovernanceCommand(institution, Map.of("policyId", "invalid", "purpose", "p",
                            "noticeVersion", "v1", "retentionClass", "short", "legalBases", List.of(" "),
                            "consentRequired", false, "active", true)), admin, "review", "bad-policy-2",
                    UUID.randomUUID()));
            for (String missing : List.of("policyId", "purpose", "noticeVersion", "retentionClass", "legalBases",
                    "consentRequired", "active")) {
                Map<String, Object> invalidPolicy = new HashMap<>();
                invalidPolicy.put("policyId", "invalid-" + missing);
                invalidPolicy.put("purpose", "privacy");
                invalidPolicy.put("noticeVersion", "v1");
                invalidPolicy.put("retentionClass", "short");
                invalidPolicy.put("legalBases", List.of("legal-obligation"));
                invalidPolicy.put("consentRequired", false);
                invalidPolicy.put("active", true);
                invalidPolicy.remove(missing);
                assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-policies",
                        new PrivacyDtos.GovernanceCommand(institution, invalidPolicy), admin, "review",
                        "missing-policy-" + missing, UUID.randomUUID()));
            }
            Map<String, Object> wrongTypes = new HashMap<>();
            wrongTypes.put("policyId", "wrong-types");
            wrongTypes.put("purpose", "privacy");
            wrongTypes.put("noticeVersion", "v1");
            wrongTypes.put("retentionClass", "short");
            wrongTypes.put("legalBases", "legal-obligation");
            wrongTypes.put("consentRequired", false);
            wrongTypes.put("active", true);
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-policies",
                    new PrivacyDtos.GovernanceCommand(institution, wrongTypes), admin, "review", "wrong-policy-bases",
                    UUID.randomUUID()));
            wrongTypes.put("legalBases", List.of());
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-policies",
                    new PrivacyDtos.GovernanceCommand(institution, wrongTypes), admin, "review", "empty-policy-bases",
                    UUID.randomUUID()));
            wrongTypes.put("legalBases", List.of("legal-obligation"));
            wrongTypes.put("consentRequired", "false");
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-policies",
                    new PrivacyDtos.GovernanceCommand(institution, wrongTypes), admin, "review", "wrong-policy-consent",
                    UUID.randomUUID()));
            wrongTypes.put("consentRequired", false);
            wrongTypes.put("active", false);
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-policies",
                    new PrivacyDtos.GovernanceCommand(institution, wrongTypes), admin, "review", "inactive-policy",
                    UUID.randomUUID()));
            Map<String, Object> hold = Map.of("institutionId", institution.toString(), "subjectRef", "other-hold-subject",
                    "reason", "litigation");
            assertEquals("COMPLETED", service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution, hold), admin, "review", "good-hold",
                    UUID.randomUUID()).status());
            assertEquals("DUPLICATE", service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution, hold), admin, "review", "good-hold",
                    UUID.randomUUID()).status());
            assertStatus(HttpStatus.CONFLICT, () -> service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution, Map.of("subjectRef", "other-hold-subject",
                            "reason", "different")), admin, "review", "good-hold", UUID.randomUUID()));
            for (String operation : List.of("privacy-notices", "privacy-retention-policies", "privacy-transfers",
                    "privacy-processing-activities", "privacy-dpias", "privacy-breaches", "privacy-data-inventory",
                    "privacy-consent-records")) {
                assertEquals("COMPLETED", service.governance(operation,
                        new PrivacyDtos.GovernanceCommand(institution, Map.of()), admin, "review", operation + "-key",
                        UUID.randomUUID()).status());
            }
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "select count(*) from privacy_governance_records where institution_id = ?")) {
                statement.setObject(1, institution);
                try (var result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertEquals(10, result.getLong(1));
                }
            }
        }
    }

    @Test
    void failClosedBranchesAndGovernanceValidation() throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load().migrate();
            PGSimpleDataSource dataSource = new PGSimpleDataSource();
            dataSource.setURL(postgres.getJdbcUrl());
            dataSource.setUser(postgres.getUsername());
            dataSource.setPassword(postgres.getPassword());
            UUID institution = UUID.randomUUID();
            UUID unconfiguredInstitution = UUID.randomUUID();
            seedPolicy(dataSource, institution);
            PrivacyRuntimeService service = new PrivacyRuntimeService(dataSource, Clock.systemUTC(), "keycloak",
                    new InMemoryPrivateArtifactStore());
            UUID errorChallenge = UUID.randomUUID();
            Authentication subject = subject("subject-errors", institution, errorChallenge);
            Authentication unverified = Authentication.build("subject-errors", List.of(),
                    Map.of("iss", "https://issuer.example"));
            Authentication admin = admin();
            Authentication noMfa = Authentication.build("admin", List.of("platform-super-admin"),
                    Map.of("iss", "https://issuer.example"));

            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.verify(null, "verify-key", subject,
                    UUID.randomUUID()));
            assertStatus(HttpStatus.FORBIDDEN, () -> service.verify(
                    new PrivacyDtos.VerificationCommand(institution, UUID.randomUUID()), "verify-unverified",
                    unverified, UUID.randomUUID()));
            UUID verification = service.verify(new PrivacyDtos.VerificationCommand(institution, errorChallenge),
                    "verify-errors", subject, UUID.randomUUID()).verificationId();
            assertEquals(verification, service.verify(new PrivacyDtos.VerificationCommand(institution, errorChallenge),
                    "verify-existing-challenge", subject, UUID.randomUUID()).verificationId());
            UUID expiredChallenge = UUID.randomUUID();
            Authentication expiredSubject = subject("subject-errors", institution, expiredChallenge);
            UUID expiredVerification = service.verify(new PrivacyDtos.VerificationCommand(institution, expiredChallenge),
                    "verify-expired", expiredSubject, UUID.randomUUID()).verificationId();
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "update privacy_verifications set expires_at = now() - interval '1 second' where verification_id = ?")) {
                statement.setObject(1, expiredVerification);
                statement.executeUpdate();
            }
            assertStatus(HttpStatus.FORBIDDEN, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(institution, expiredVerification), "expired-verification",
                    expiredSubject, UUID.randomUUID()));
            assertEquals(verification, service.verify(new PrivacyDtos.VerificationCommand(institution, errorChallenge),
                    "verify-errors", subject, UUID.randomUUID()).verificationId());
            UUID conflictChallenge = UUID.randomUUID();
            Authentication conflictSubject = subject("subject-errors", institution, conflictChallenge);
            assertStatus(HttpStatus.CONFLICT, () -> service.verify(
                    new PrivacyDtos.VerificationCommand(institution, conflictChallenge), "verify-errors",
                    conflictSubject, UUID.randomUUID()));
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(institution, verification, "PORTABILITY"), "type-mismatch",
                    subject, UUID.randomUUID()));
            assertStatus(HttpStatus.FORBIDDEN, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(institution, UUID.randomUUID()), "bad-verification",
                    subject, UUID.randomUUID()));
            assertStatus(HttpStatus.FORBIDDEN, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(unconfiguredInstitution, verification), "no-policy",
                    subject, UUID.randomUUID()));
            Authentication noPolicySubject = subject("subject-no-policy", unconfiguredInstitution, UUID.randomUUID());
            assertStatus(HttpStatus.FORBIDDEN, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(unconfiguredInstitution, UUID.randomUUID()), "no-policy-real",
                    noPolicySubject, UUID.randomUUID()));
            assertStatus(HttpStatus.NOT_FOUND, () -> service.status(UUID.randomUUID(), subject, UUID.randomUUID()));
            assertStatus(HttpStatus.NOT_FOUND, () -> service.withdrawConsent(
                    new PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), "placement"),
                    subject, "withdraw-missing", UUID.randomUUID()));
            Authentication noActiveVerification = subject("subject-no-verification", institution, UUID.randomUUID());
            assertStatus(HttpStatus.FORBIDDEN, () -> service.withdrawConsent(
                    new PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), "placement"),
                    noActiveVerification, "withdraw-unverified", UUID.randomUUID()));
            UUID consentId = UUID.randomUUID();
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         insert into privacy_consents(consent_id, institution_id, subject_ref, purpose, status, effective_at)
                         values (?, ?, ?, 'placement', 'GRANTED', now())
                         """)) {
                statement.setObject(1, consentId);
                statement.setObject(2, institution);
                statement.setString(3, "subject-errors");
                statement.executeUpdate();
            }
            assertEquals("COMPLETED", service.withdrawConsent(new PrivacyDtos.ConsentWithdrawalCommand(
                    institution, consentId, "placement"), subject, "withdraw-success", UUID.randomUUID()).status());
            assertEquals("DUPLICATE", service.withdrawConsent(new PrivacyDtos.ConsentWithdrawalCommand(
                    institution, consentId, "placement"), subject, "withdraw-success", UUID.randomUUID()).status());
            assertStatus(HttpStatus.UNAUTHORIZED, () -> service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution, Map.of()), null, "reason", "auth-key",
                    UUID.randomUUID()));
            assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution, Map.of()), noMfa, "reason", "mfa-key",
                    UUID.randomUUID()));
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("unknown",
                    new PrivacyDtos.GovernanceCommand(institution, Map.of()), admin, "reason", "unknown-key",
                    UUID.randomUUID()));

            var rejectedRequest = service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(institution, verification), "reject-request", subject,
                    UUID.randomUUID());
            assertStatus(HttpStatus.NOT_FOUND, () -> service.decide(UUID.randomUUID(), true,
                    new PrivacyDtos.AdminCommand(institution), admin, "reason", UUID.randomUUID(), "missing-decision"));
            var rejected = service.decide(rejectedRequest.requestId(), false,
                    new PrivacyDtos.AdminCommand(institution), admin, "reason", UUID.randomUUID(), "reject-decision");
            assertEquals("REJECTED", rejected.status());
            assertEquals("REJECTED", service.decide(rejectedRequest.requestId(), false,
                    new PrivacyDtos.AdminCommand(institution), admin, "reason", UUID.randomUUID(),
                    "reject-decision").status());
            assertStatus(HttpStatus.CONFLICT, () -> service.decide(rejectedRequest.requestId(), false,
                    new PrivacyDtos.AdminCommand(institution), admin, "reason", UUID.randomUUID(),
                    "reject-decision-2"));
            assertStatus(HttpStatus.NOT_FOUND, () -> service.export(UUID.randomUUID(),
                    new PrivacyDtos.ExportCommand(institution, "JSON"), admin, "reason", "missing-export",
                    UUID.randomUUID()));
            assertStatus(HttpStatus.NOT_FOUND, () -> service.export(rejectedRequest.requestId(),
                    new PrivacyDtos.ExportCommand(institution, "JSON"), admin, "reason", "rejected-export",
                    UUID.randomUUID()));
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.export(rejectedRequest.requestId(),
                    new PrivacyDtos.ExportCommand(institution, "XML"), admin, "reason", "bad-format",
                    UUID.randomUUID()));

            Map<String, Object> policy = Map.of("policyId", "runtime-policy", "purpose", "privacy",
                    "legalBases", List.of("legal-obligation", "consent"), "noticeVersion", "v2",
                    "retentionClass", "short", "consentRequired", false, "active", true);
            service.governance("privacy-policies", new PrivacyDtos.GovernanceCommand(institution, policy),
                    admin, "policy review", "policy-key", UUID.randomUUID());
            assertEquals("DUPLICATE", service.governance("privacy-policies",
                    new PrivacyDtos.GovernanceCommand(institution, policy), admin, "policy review", "policy-key",
                    UUID.randomUUID()).status());
            assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-holds",
                    new PrivacyDtos.GovernanceCommand(institution,
                            Map.of("institutionId", unconfiguredInstitution, "subjectRef", "subject-errors",
                                    "reason", "mismatch")),
                    admin, "hold review", "hold-mismatch", UUID.randomUUID()));
            assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-breaches",
                    new PrivacyDtos.GovernanceCommand(institution,
                            Map.of("institutionId", unconfiguredInstitution, "decision", "notify")),
                    admin, "breach review", "breach-mismatch", UUID.randomUUID()));
        }
    }

    @Test
    void removesPrivateObjectWhenAuditCommitFails() throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()).load().migrate();
            PGSimpleDataSource dataSource = new PGSimpleDataSource();
            dataSource.setURL(postgres.getJdbcUrl());
            dataSource.setUser(postgres.getUsername());
            dataSource.setPassword(postgres.getPassword());
            UUID institution = UUID.randomUUID();
            seedPolicy(dataSource, institution);
            InMemoryPrivateArtifactStore store = new InMemoryPrivateArtifactStore();
            PrivacyRuntimeService service = new PrivacyRuntimeService(dataSource, Clock.systemUTC(), "keycloak", store);
            UUID challenge = UUID.randomUUID();
            Authentication subject = subject("subject-cleanup", institution, challenge);
            Authentication admin = admin();
            UUID verification = service.verify(new PrivacyDtos.VerificationCommand(institution, challenge),
                    "cleanup-verification", subject, UUID.randomUUID()).verificationId();
            var request = service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(institution, verification), "cleanup-request", subject,
                    UUID.randomUUID());
            service.decide(request.requestId(), true, new PrivacyDtos.AdminCommand(institution), admin,
                    "review", UUID.randomUUID(), "cleanup-approval");
            UUID secondChallenge = UUID.randomUUID();
            Authentication secondSubject = subject("subject-cleanup-2", institution, secondChallenge);
            UUID secondVerification = service.verify(new PrivacyDtos.VerificationCommand(institution, secondChallenge),
                    "cleanup-verification-2", secondSubject, UUID.randomUUID()).verificationId();
            var secondRequest = service.submit(PrivacyOperations.RequestType.ACCESS,
                    new PrivacyDtos.RequestCommand(institution, secondVerification), "cleanup-request-2", secondSubject,
                    UUID.randomUUID());
            service.decide(secondRequest.requestId(), true, new PrivacyDtos.AdminCommand(institution), admin,
                    "review", UUID.randomUUID(), "cleanup-approval-2");
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement("drop table privacy_audit")) {
                statement.executeUpdate();
            }
            assertStatus(HttpStatus.SERVICE_UNAVAILABLE, () -> service.export(request.requestId(),
                    new PrivacyDtos.ExportCommand(institution, "JSON"), admin, "export", "cleanup-export",
                    UUID.randomUUID()));
            assertEquals(0, store.size());
            FailingDeleteStore failingStore = new FailingDeleteStore();
            PrivacyRuntimeService failingCleanup = new PrivacyRuntimeService(dataSource, Clock.systemUTC(), "keycloak",
                    failingStore);
            assertStatus(HttpStatus.SERVICE_UNAVAILABLE, () -> failingCleanup.export(secondRequest.requestId(),
                    new PrivacyDtos.ExportCommand(institution, "JSON"), admin, "export", "cleanup-export-2",
                    UUID.randomUUID()));
            assertEquals(1, failingStore.size());
            FailingPutStore failingPutStore = new FailingPutStore();
            PrivacyRuntimeService failingPut = new PrivacyRuntimeService(dataSource, Clock.systemUTC(), "keycloak",
                    failingPutStore);
            assertStatus(HttpStatus.SERVICE_UNAVAILABLE, () -> failingPut.export(secondRequest.requestId(),
                    new PrivacyDtos.ExportCommand(institution, "JSON"), admin, "export", "cleanup-export-3",
                    UUID.randomUUID()));
            assertEquals(0, failingPutStore.size());
        }
    }

    private static void assertStatus(HttpStatus expected, Executable action) {
        PrivacyRuntimeException exception = assertThrows(PrivacyRuntimeException.class, action);
        assertEquals(expected, exception.status());
    }

    private static Authentication subject(String subject, UUID institutionId, UUID challengeId) {
        return Authentication.build(subject, List.of(), Map.of("iss", "https://issuer.example",
                "mfa_assurance_source", "keycloak", "privacy_subject_verified", "true",
                "institution_id", institutionId.toString(), "privacy_challenge_id", challengeId.toString(),
                "privacy_verification_expires_at", Instant.now().plusSeconds(3600).toString()));
    }

    private static Authentication admin() {
        return Authentication.build("admin", List.of("platform-super-admin"), Map.of(
                "iss", "https://issuer.example", "mfa_assurance", "MFA_RECENT",
                "mfa_assurance_source", "keycloak"));
    }

    private static Authentication admin(UUID institutionId) {
        return Authentication.build("admin", List.of("platform-super-admin"), Map.of(
                "iss", "https://issuer.example", "mfa_assurance", "MFA_RECENT",
                "mfa_assurance_source", "keycloak", "institution_id", institutionId.toString()));
    }

    private static Authentication adminWithoutMfa(UUID institutionId) {
        return Authentication.build("admin", List.of("platform-super-admin"), Map.of(
                "iss", "https://issuer.example", "institution_id", institutionId.toString()));
    }

    private static void seedPolicy(PGSimpleDataSource dataSource, UUID institutionId) throws Exception {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement("""
                insert into privacy_policies(policy_id, institution_id, purpose, legal_basis, notice_version,
                  retention_class, consent_required, active, recorded_at)
                values ('default', ?, 'privacy', 'legal-obligation', 'v1', 'short', false, true, now())
                """)) {
            statement.setObject(1, institutionId);
            statement.executeUpdate();
        }
    }

    private static final class FailingDeleteStore implements PrivateArtifactStore {
        private final InMemoryPrivateArtifactStore delegate = new InMemoryPrivateArtifactStore();

        @Override
        public void put(UUID artifactId, byte[] content, String format) {
            delegate.put(artifactId, content, format);
        }

        @Override
        public byte[] get(UUID artifactId, String format) {
            return delegate.get(artifactId, format);
        }

        @Override
        public void delete(UUID artifactId, String format) {
            throw new PrivacyRuntimeException(HttpStatus.SERVICE_UNAVAILABLE,
                    "PRIVACY_STORAGE_UNAVAILABLE", "private artifact storage unavailable");
        }

        int size() {
            return delegate.size();
        }
    }

    private static final class FailingPutStore implements PrivateArtifactStore {
        private final InMemoryPrivateArtifactStore delegate = new InMemoryPrivateArtifactStore();

        @Override
        public void put(UUID artifactId, byte[] content, String format) {
            delegate.put(artifactId, content, format);
            throw new PrivacyRuntimeException(HttpStatus.SERVICE_UNAVAILABLE,
                    "PRIVACY_STORAGE_UNAVAILABLE", "private artifact storage unavailable");
        }

        @Override
        public byte[] get(UUID artifactId, String format) {
            return delegate.get(artifactId, format);
        }

        @Override
        public void delete(UUID artifactId, String format) {
            delegate.delete(artifactId, format);
        }

        int size() {
            return delegate.size();
        }
    }
}
