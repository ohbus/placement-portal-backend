package com.subhrodip.placementportal.audit.privacy

import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.containers.PostgreSQLContainer
import java.nio.charset.StandardCharsets
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal class PrivacyRuntimePostgresTest {
    @Test
    fun persistsScopedRequestsAndRejectsChangedIntent() {
        PostgreSQLContainer<Nothing>("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).load().migrate()
            val dataSource = PGSimpleDataSource().apply {
                setURL(postgres.jdbcUrl)
                user = postgres.username
                password = postgres.password
            }
            val firstInstitution = UUID.randomUUID()
            val secondInstitution = UUID.randomUUID()
            seedPolicy(dataSource, firstInstitution)
            seedPolicy(dataSource, secondInstitution)

            val service = PrivacyRuntimeService(
                dataSource,
                Clock.systemUTC(),
                "keycloak",
                InMemoryPrivateArtifactStore(),
            )
            val firstChallenge = UUID.randomUUID()
            val firstSubject = subject("subject-one", firstInstitution, firstChallenge)
            val verification = service.verify(
                PrivacyDtos.VerificationCommand(firstInstitution, firstChallenge),
                "verification-key-1",
                firstSubject,
                UUID.randomUUID(),
            ).verificationId
            val first = service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(firstInstitution, verification),
                "shared-key-1",
                firstSubject,
                UUID.randomUUID(),
            )
            assertEquals(
                "ACCESS",
                service.submit(
                    PrivacyOperations.RequestType.ACCESS,
                    PrivacyDtos.RequestCommand(firstInstitution, verification, "ACCESS"),
                    "typed-access-key",
                    firstSubject,
                    UUID.randomUUID(),
                ).type,
            )
            val duplicate = service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(firstInstitution, verification),
                "shared-key-1",
                firstSubject,
                UUID.randomUUID(),
            )
            assertEquals(first.requestId, duplicate.requestId)
            val alternateChallenge = UUID.randomUUID()
            val alternateVerification = service.verify(
                PrivacyDtos.VerificationCommand(firstInstitution, alternateChallenge),
                "verification-key-alt",
                subject("subject-one", firstInstitution, alternateChallenge),
                UUID.randomUUID(),
            ).verificationId
            assertStatus(HttpStatus.CONFLICT) {
                service.submit(
                    PrivacyOperations.RequestType.ACCESS,
                    PrivacyDtos.RequestCommand(firstInstitution, alternateVerification),
                    "shared-key-1",
                    firstSubject,
                    UUID.randomUUID(),
                )
            }
            assertEquals(
                first.requestId,
                PrivacyRuntimeService(dataSource, Clock.systemUTC(), "keycloak")
                    .status(first.requestId, firstSubject, UUID.randomUUID())
                    .requestId,
            )
            assertEquals(
                first.requestId,
                service.status(first.requestId, admin(firstInstitution), UUID.randomUUID()).requestId,
            )
            assertStatus(HttpStatus.NOT_FOUND) {
                service.status(first.requestId, adminWithoutMfa(firstInstitution), UUID.randomUUID())
            }
            assertStatus(HttpStatus.NOT_FOUND) {
                service.status(first.requestId, admin(), UUID.randomUUID())
            }
            val wrongInstitutionSubject = subject("subject-one", secondInstitution, firstChallenge)
            assertStatus(HttpStatus.NOT_FOUND) {
                service.status(first.requestId, wrongInstitutionSubject, UUID.randomUUID())
            }
            assertStatus(HttpStatus.NOT_FOUND) {
                service.status(
                    first.requestId,
                    subject("different-subject", firstInstitution, firstChallenge),
                    UUID.randomUUID(),
                )
            }
            assertStatus(HttpStatus.NOT_FOUND) {
                service.decide(
                    first.requestId,
                    true,
                    PrivacyDtos.AdminCommand(secondInstitution),
                    admin(),
                    "review",
                    UUID.randomUUID(),
                    "wrong-institution-decision",
                )
            }

            assertThrows(PrivacyRuntimeException::class.java) {
                service.submit(
                    PrivacyOperations.RequestType.PORTABILITY,
                    PrivacyDtos.RequestCommand(firstInstitution, UUID.randomUUID()),
                    "shared-key-1",
                    firstSubject,
                    UUID.randomUUID(),
                )
            }

            val secondChallenge = UUID.randomUUID()
            val secondSubject = subject("subject-one", secondInstitution, secondChallenge)
            val secondVerification = service.verify(
                PrivacyDtos.VerificationCommand(secondInstitution, secondChallenge),
                "verification-key-2",
                secondSubject,
                UUID.randomUUID(),
            ).verificationId
            val independent = service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(secondInstitution, secondVerification),
                "shared-key-1",
                secondSubject,
                UUID.randomUUID(),
            )
            assertNotEquals(first.requestId, independent.requestId)
            val start = CountDownLatch(1)
            val executor = Executors.newFixedThreadPool(2)
            try {
                val racingFirst = executor.submit(
                    Callable {
                        start.await(5, TimeUnit.SECONDS)
                        service.submit(
                            PrivacyOperations.RequestType.ACCESS,
                            PrivacyDtos.RequestCommand(secondInstitution, secondVerification),
                            "racing-key",
                            secondSubject,
                            UUID.randomUUID(),
                        )
                    },
                )
                val racingSecond = executor.submit(
                    Callable {
                        start.await(5, TimeUnit.SECONDS)
                        service.submit(
                            PrivacyOperations.RequestType.ACCESS,
                            PrivacyDtos.RequestCommand(secondInstitution, secondVerification),
                            "racing-key",
                            secondSubject,
                            UUID.randomUUID(),
                        )
                    },
                )
                start.countDown()
                assertEquals(
                    racingFirst.get(10, TimeUnit.SECONDS).requestId,
                    racingSecond.get(10, TimeUnit.SECONDS).requestId,
                )
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun legalHoldBlocksErasureAndExpiredArtifactsAreUnavailable() {
        PostgreSQLContainer<Nothing>("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).load().migrate()
            val dataSource = PGSimpleDataSource().apply {
                setURL(postgres.jdbcUrl)
                user = postgres.username
                password = postgres.password
            }
            val institution = UUID.randomUUID()
            seedPolicy(dataSource, institution)
            val service = PrivacyRuntimeService(
                dataSource,
                Clock.systemUTC(),
                "keycloak",
                InMemoryPrivateArtifactStore(),
            )
            val holdChallenge = UUID.randomUUID()
            val subject = subject("subject-hold", institution, holdChallenge)
            val admin = admin()
            val verification = service.verify(
                PrivacyDtos.VerificationCommand(institution, holdChallenge),
                "hold-verification",
                subject,
                UUID.randomUUID(),
            ).verificationId
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, mapOf("subjectRef" to "subject-hold", "reason" to "litigation")),
                admin,
                "legal review",
                "hold-key-1",
                UUID.randomUUID(),
            )
            assertEquals(
                "COMPLETED",
                service.governance(
                    "privacy-holds",
                    PrivacyDtos.GovernanceCommand(
                        institution,
                        mapOf(
                            "institutionId" to institution.toString(),
                            "subjectRef" to "subject-hold-match",
                            "reason" to "litigation",
                        ),
                    ),
                    admin,
                    "legal review",
                    "hold-key-match",
                    UUID.randomUUID(),
                ).status,
            )
            assertStatus(HttpStatus.FORBIDDEN) {
                service.governance(
                    "privacy-holds",
                    PrivacyDtos.GovernanceCommand(
                        institution,
                        mapOf(
                            "institutionId" to UUID.randomUUID().toString(),
                            "subjectRef" to "subject-hold-mismatch",
                            "reason" to "litigation",
                        ),
                    ),
                    admin,
                    "legal review",
                    "hold-key-mismatch",
                    UUID.randomUUID(),
                )
            }
            val hold = assertThrows(PrivacyRuntimeException::class.java) {
                service.submit(
                    PrivacyOperations.RequestType.ERASURE,
                    PrivacyDtos.RequestCommand(institution, verification),
                    "erase-key-1",
                    subject,
                    UUID.randomUUID(),
                )
            }
            assertEquals(HttpStatus.CONFLICT, hold.status)

            val expiryChallenge = UUID.randomUUID()
            val expirySubject = subject("subject-hold", institution, expiryChallenge)
            val secondVerification = service.verify(
                PrivacyDtos.VerificationCommand(institution, expiryChallenge),
                "expiry-verification",
                expirySubject,
                UUID.randomUUID(),
            ).verificationId
            val request = service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(institution, secondVerification),
                "access-key-1",
                expirySubject,
                UUID.randomUUID(),
            )
            service.decide(
                request.requestId,
                true,
                PrivacyDtos.AdminCommand(institution),
                admin,
                "privacy review",
                UUID.randomUUID(),
                "approve-key-1",
            )
            val artifact = service.export(
                request.requestId,
                PrivacyDtos.ExportCommand(institution, "JSON"),
                admin,
                "privacy export",
                "export-key-1",
                UUID.randomUUID(),
            )
            val json = String(
                service.download(
                    request.requestId,
                    artifact.artifactId,
                    artifact.downloadCapability,
                    expirySubject,
                    UUID.randomUUID(),
                ),
                StandardCharsets.UTF_8,
            )
            assertTrue(json.contains("\"requestId\":\"${request.requestId}\""))
            assertEquals(
                artifact.artifactId,
                service.export(
                    request.requestId,
                    PrivacyDtos.ExportCommand(institution, "JSON"),
                    admin,
                    "privacy export",
                    "export-key-2",
                    UUID.randomUUID(),
                ).artifactId,
            )
            assertStatus(HttpStatus.NOT_FOUND) {
                service.export(
                    request.requestId,
                    PrivacyDtos.ExportCommand(UUID.randomUUID(), "JSON"),
                    admin,
                    "privacy export",
                    "export-wrong-scope",
                    UUID.randomUUID(),
                )
            }
            assertStatus(HttpStatus.GONE) {
                service.download(
                    request.requestId,
                    artifact.artifactId,
                    "wrong-capability",
                    expirySubject,
                    UUID.randomUUID(),
                )
            }
            assertStatus(HttpStatus.GONE) {
                service.download(request.requestId, artifact.artifactId, null, expirySubject, UUID.randomUUID())
            }
            assertStatus(HttpStatus.GONE) {
                service.download(
                    request.requestId,
                    artifact.artifactId,
                    artifact.downloadCapability,
                    adminWithoutMfa(institution),
                    UUID.randomUUID(),
                )
            }
            assertTrue(
                service.download(
                    request.requestId,
                    artifact.artifactId,
                    artifact.downloadCapability,
                    admin(institution),
                    UUID.randomUUID(),
                ).isNotEmpty(),
            )
            assertStatus(HttpStatus.NOT_FOUND) {
                service.download(
                    request.requestId,
                    UUID.randomUUID(),
                    artifact.downloadCapability,
                    expirySubject,
                    UUID.randomUUID(),
                )
            }
            assertStatus(HttpStatus.GONE) {
                service.download(
                    request.requestId,
                    artifact.artifactId,
                    artifact.downloadCapability,
                    subject("different-subject", institution, expiryChallenge),
                    UUID.randomUUID(),
                )
            }
            val wrongInstitutionSubject = subject("subject-hold", UUID.randomUUID(), expiryChallenge)
            assertStatus(HttpStatus.GONE) {
                service.download(
                    request.requestId,
                    artifact.artifactId,
                    artifact.downloadCapability,
                    wrongInstitutionSubject,
                    UUID.randomUUID(),
                )
            }
            val csvChallenge = UUID.randomUUID()
            val csvSubject = subject("subject-hold", institution, csvChallenge)
            val csvVerification = service.verify(
                PrivacyDtos.VerificationCommand(institution, csvChallenge),
                "csv-verification",
                csvSubject,
                UUID.randomUUID(),
            ).verificationId
            val csvRequest = service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(institution, csvVerification),
                "csv-request",
                csvSubject,
                UUID.randomUUID(),
            )
            service.decide(
                csvRequest.requestId,
                true,
                PrivacyDtos.AdminCommand(institution),
                admin,
                "privacy review",
                UUID.randomUUID(),
                "csv-approve",
            )
            dataSource.connection.use { connection ->
                connection.prepareStatement("update privacy_requests set status = 'IN_PROGRESS' where request_id = ?").use { statement ->
                    statement.setObject(1, csvRequest.requestId)
                    statement.executeUpdate()
                }
            }
            val csvArtifact = service.export(
                csvRequest.requestId,
                PrivacyDtos.ExportCommand(institution, "CSV"),
                admin,
                "privacy export",
                "csv-export",
                UUID.randomUUID(),
            )
            val csv = String(
                service.download(
                    csvRequest.requestId,
                    csvArtifact.artifactId,
                    csvArtifact.downloadCapability,
                    csvSubject,
                    UUID.randomUUID(),
                ),
                StandardCharsets.UTF_8,
            )
            assertTrue(csv.startsWith("requestId,institutionId,subjectRef,type,status,artifactId,expiresAt"))
            dataSource.connection.use { connection ->
                connection.prepareStatement("update privacy_artifacts set expires_at = ? where artifact_id = ?").use { statement ->
                    statement.setTimestamp(1, Timestamp.from(Instant.now().minusSeconds(1)))
                    statement.setObject(2, artifact.artifactId)
                    statement.executeUpdate()
                }
            }
            val expired = assertThrows(PrivacyRuntimeException::class.java) {
                service.download(
                    request.requestId,
                    artifact.artifactId,
                    artifact.downloadCapability,
                    expirySubject,
                    UUID.randomUUID(),
                )
            }
            assertEquals(HttpStatus.GONE, expired.status)
        }
    }

    @Test
    fun approvesErasureAndExercisesGovernanceRecordValidation() {
        PostgreSQLContainer<Nothing>("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).load().migrate()
            val dataSource = PGSimpleDataSource().apply {
                setURL(postgres.jdbcUrl)
                user = postgres.username
                password = postgres.password
            }
            val institution = UUID.randomUUID()
            seedPolicy(dataSource, institution)
            val service = PrivacyRuntimeService(
                dataSource,
                Clock.systemUTC(),
                "keycloak",
                InMemoryPrivateArtifactStore(),
            )
            val challenge = UUID.randomUUID()
            val subject = subject("subject-erasure", institution, challenge)
            val admin = admin(institution)
            val verification = service.verify(
                PrivacyDtos.VerificationCommand(institution, challenge),
                "erasure-verification",
                subject,
                UUID.randomUUID(),
            ).verificationId
            val request = service.submit(
                PrivacyOperations.RequestType.ERASURE,
                PrivacyDtos.RequestCommand(institution, verification),
                "erasure-request",
                subject,
                UUID.randomUUID(),
            )
            val approved = service.decide(
                request.requestId,
                true,
                PrivacyDtos.AdminCommand(institution),
                admin,
                "erasure approval",
                UUID.randomUUID(),
                "erasure-approval",
            )
            assertEquals("APPROVED", approved.status)
            val duplicateArtifact = service.export(
                request.requestId,
                PrivacyDtos.ExportCommand(institution, "JSON"),
                admin,
                "export",
                "duplicate-artifact",
                UUID.randomUUID(),
            )
            dataSource.connection.use { connection ->
                connection.prepareStatement("delete from privacy_artifacts where artifact_id = ?").use { statement ->
                    statement.setObject(1, duplicateArtifact.artifactId)
                    statement.executeUpdate()
                }
            }
            assertStatus(HttpStatus.CONFLICT) {
                service.export(
                    request.requestId,
                    PrivacyDtos.ExportCommand(institution, "JSON"),
                    admin,
                    "export",
                    "duplicate-artifact",
                    UUID.randomUUID(),
                )
            }
            dataSource.connection.use { connection ->
                connection.prepareStatement("select count(*) from privacy_tombstones where request_id = ?").use { statement ->
                    statement.setObject(1, request.requestId)
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals(1L, result.getLong(1))
                    }
                }
            }
            val heldRequest = service.submit(
                PrivacyOperations.RequestType.ERASURE,
                PrivacyDtos.RequestCommand(institution, verification),
                "held-erasure-request",
                subject,
                UUID.randomUUID(),
            )
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, mapOf("subjectRef" to "subject-erasure", "reason" to "litigation")),
                admin,
                "review",
                "held-erasure-hold",
                UUID.randomUUID(),
            )
            assertStatus(HttpStatus.CONFLICT) {
                service.decide(
                    heldRequest.requestId,
                    true,
                    PrivacyDtos.AdminCommand(institution),
                    admin,
                    "erasure approval",
                    UUID.randomUUID(),
                    "held-erasure-approval",
                )
            }
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance("privacy-holds", PrivacyDtos.GovernanceCommand(institution, null), admin, "review", "bad-hold-1", UUID.randomUUID())
            }
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance("privacy-holds", PrivacyDtos.GovernanceCommand(institution, "not-a-record"), admin, "review", "bad-hold-2", UUID.randomUUID())
            }
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance(
                    "privacy-holds",
                    PrivacyDtos.GovernanceCommand(institution, mapOf("subjectRef" to "subject-erasure")),
                    admin,
                    "review",
                    "bad-hold-3",
                    UUID.randomUUID(),
                )
            }
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance(
                    "privacy-holds",
                    PrivacyDtos.GovernanceCommand(institution, mapOf("subjectRef" to "subject-erasure", "reason" to "x".repeat(501))),
                    admin,
                    "review",
                    "bad-hold-4",
                    UUID.randomUUID(),
                )
            }
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance(
                    "privacy-holds",
                    PrivacyDtos.GovernanceCommand(institution, mapOf("subjectRef" to "x".repeat(129), "reason" to "reason")),
                    admin,
                    "review",
                    "bad-hold-5",
                    UUID.randomUUID(),
                )
            }
            val nullSubjectHold = hashMapOf<String, Any?>("subjectRef" to null, "reason" to "reason")
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance("privacy-holds", PrivacyDtos.GovernanceCommand(institution, nullSubjectHold), admin, "review", "bad-hold-6", UUID.randomUUID())
            }
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance(
                    "privacy-holds",
                    PrivacyDtos.GovernanceCommand(institution, mapOf("subjectRef" to "   ", "reason" to "reason")),
                    admin,
                    "review",
                    "bad-hold-7",
                    UUID.randomUUID(),
                )
            }
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance("privacy-policies", PrivacyDtos.GovernanceCommand(institution, "not-a-policy"), admin, "review", "bad-policy-1", UUID.randomUUID())
            }
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance(
                    "privacy-policies",
                    PrivacyDtos.GovernanceCommand(
                        institution,
                        mapOf(
                            "policyId" to "invalid",
                            "purpose" to "p",
                            "noticeVersion" to "v1",
                            "retentionClass" to "short",
                            "legalBases" to listOf(" "),
                            "consentRequired" to false,
                            "active" to true,
                        ),
                    ),
                    admin,
                    "review",
                    "bad-policy-2",
                    UUID.randomUUID(),
                )
            }
            for (missing in listOf("policyId", "purpose", "noticeVersion", "retentionClass", "legalBases", "consentRequired", "active")) {
                val invalidPolicy = hashMapOf<String, Any>(
                    "policyId" to "invalid-$missing",
                    "purpose" to "privacy",
                    "noticeVersion" to "v1",
                    "retentionClass" to "short",
                    "legalBases" to listOf("legal-obligation"),
                    "consentRequired" to false,
                    "active" to true,
                )
                invalidPolicy.remove(missing)
                assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                    service.governance(
                        "privacy-policies",
                        PrivacyDtos.GovernanceCommand(institution, invalidPolicy),
                        admin,
                        "review",
                        "missing-policy-$missing",
                        UUID.randomUUID(),
                    )
                }
            }
            val wrongTypes = hashMapOf<String, Any>(
                "policyId" to "wrong-types",
                "purpose" to "privacy",
                "noticeVersion" to "v1",
                "retentionClass" to "short",
                "legalBases" to "legal-obligation",
                "consentRequired" to false,
                "active" to true,
            )
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance("privacy-policies", PrivacyDtos.GovernanceCommand(institution, wrongTypes), admin, "review", "wrong-policy-bases", UUID.randomUUID())
            }
            wrongTypes["legalBases"] = emptyList<String>()
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance("privacy-policies", PrivacyDtos.GovernanceCommand(institution, wrongTypes), admin, "review", "empty-policy-bases", UUID.randomUUID())
            }
            wrongTypes["legalBases"] = listOf("legal-obligation")
            wrongTypes["consentRequired"] = "false"
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance("privacy-policies", PrivacyDtos.GovernanceCommand(institution, wrongTypes), admin, "review", "wrong-policy-consent", UUID.randomUUID())
            }
            wrongTypes["consentRequired"] = false
            wrongTypes["active"] = false
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance("privacy-policies", PrivacyDtos.GovernanceCommand(institution, wrongTypes), admin, "review", "inactive-policy", UUID.randomUUID())
            }
            val hold = mapOf("institutionId" to institution.toString(), "subjectRef" to "other-hold-subject", "reason" to "litigation")
            assertEquals(
                "COMPLETED",
                service.governance("privacy-holds", PrivacyDtos.GovernanceCommand(institution, hold), admin, "review", "good-hold", UUID.randomUUID()).status,
            )
            assertEquals(
                "DUPLICATE",
                service.governance("privacy-holds", PrivacyDtos.GovernanceCommand(institution, hold), admin, "review", "good-hold", UUID.randomUUID()).status,
            )
            assertStatus(HttpStatus.CONFLICT) {
                service.governance(
                    "privacy-holds",
                    PrivacyDtos.GovernanceCommand(institution, mapOf("subjectRef" to "other-hold-subject", "reason" to "different")),
                    admin,
                    "review",
                    "good-hold",
                    UUID.randomUUID(),
                )
            }
            for (operation in listOf(
                "privacy-notices",
                "privacy-retention-policies",
                "privacy-transfers",
                "privacy-processing-activities",
                "privacy-dpias",
                "privacy-breaches",
                "privacy-data-inventory",
                "privacy-consent-records",
            )) {
                assertEquals(
                    "COMPLETED",
                    service.governance(operation, PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()), admin, "review", "$operation-key", UUID.randomUUID()).status,
                )
            }
            dataSource.connection.use { connection ->
                connection.prepareStatement("select count(*) from privacy_governance_records where institution_id = ?").use { statement ->
                    statement.setObject(1, institution)
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals(10L, result.getLong(1))
                    }
                }
            }
        }
    }

    @Test
    fun failClosedBranchesAndGovernanceValidation() {
        PostgreSQLContainer<Nothing>("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).load().migrate()
            val dataSource = PGSimpleDataSource().apply {
                setURL(postgres.jdbcUrl)
                user = postgres.username
                password = postgres.password
            }
            val institution = UUID.randomUUID()
            val unconfiguredInstitution = UUID.randomUUID()
            seedPolicy(dataSource, institution)
            val service = PrivacyRuntimeService(
                dataSource,
                Clock.systemUTC(),
                "keycloak",
                InMemoryPrivateArtifactStore(),
            )
            val errorChallenge = UUID.randomUUID()
            val subject = subject("subject-errors", institution, errorChallenge)
            val unverified = Authentication.build("subject-errors", emptyList(), mapOf("iss" to "https://issuer.example"))
            val admin = admin()
            val noMfa = Authentication.build("admin", listOf("platform-super-admin"), mapOf("iss" to "https://issuer.example"))

            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.verify(null, "verify-key", subject, UUID.randomUUID())
            }
            assertStatus(HttpStatus.FORBIDDEN) {
                service.verify(PrivacyDtos.VerificationCommand(institution, UUID.randomUUID()), "verify-unverified", unverified, UUID.randomUUID())
            }
            val verification = service.verify(PrivacyDtos.VerificationCommand(institution, errorChallenge), "verify-errors", subject, UUID.randomUUID()).verificationId
            assertEquals(
                verification,
                service.verify(PrivacyDtos.VerificationCommand(institution, errorChallenge), "verify-existing-challenge", subject, UUID.randomUUID()).verificationId,
            )
            val expiredChallenge = UUID.randomUUID()
            val expiredSubject = subject("subject-errors", institution, expiredChallenge)
            val expiredVerification = service.verify(PrivacyDtos.VerificationCommand(institution, expiredChallenge), "verify-expired", expiredSubject, UUID.randomUUID()).verificationId
            dataSource.connection.use { connection ->
                connection.prepareStatement("update privacy_verifications set expires_at = now() - interval '1 second' where verification_id = ?").use { statement ->
                    statement.setObject(1, expiredVerification)
                    statement.executeUpdate()
                }
            }
            assertStatus(HttpStatus.FORBIDDEN) {
                service.submit(
                    PrivacyOperations.RequestType.ACCESS,
                    PrivacyDtos.RequestCommand(institution, expiredVerification),
                    "expired-verification",
                    expiredSubject,
                    UUID.randomUUID(),
                )
            }
            assertEquals(
                verification,
                service.verify(PrivacyDtos.VerificationCommand(institution, errorChallenge), "verify-errors", subject, UUID.randomUUID()).verificationId,
            )
            val conflictChallenge = UUID.randomUUID()
            val conflictSubject = subject("subject-errors", institution, conflictChallenge)
            assertStatus(HttpStatus.CONFLICT) {
                service.verify(PrivacyDtos.VerificationCommand(institution, conflictChallenge), "verify-errors", conflictSubject, UUID.randomUUID())
            }
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.submit(PrivacyOperations.RequestType.ACCESS, PrivacyDtos.RequestCommand(institution, verification, "PORTABILITY"), "type-mismatch", subject, UUID.randomUUID())
            }
            assertStatus(HttpStatus.FORBIDDEN) {
                service.submit(PrivacyOperations.RequestType.ACCESS, PrivacyDtos.RequestCommand(institution, UUID.randomUUID()), "bad-verification", subject, UUID.randomUUID())
            }
            assertStatus(HttpStatus.FORBIDDEN) {
                service.submit(PrivacyOperations.RequestType.ACCESS, PrivacyDtos.RequestCommand(unconfiguredInstitution, verification), "no-policy", subject, UUID.randomUUID())
            }
            val noPolicySubject = subject("subject-no-policy", unconfiguredInstitution, UUID.randomUUID())
            assertStatus(HttpStatus.FORBIDDEN) {
                service.submit(PrivacyOperations.RequestType.ACCESS, PrivacyDtos.RequestCommand(unconfiguredInstitution, UUID.randomUUID()), "no-policy-real", noPolicySubject, UUID.randomUUID())
            }
            assertStatus(HttpStatus.NOT_FOUND) {
                service.status(UUID.randomUUID(), subject, UUID.randomUUID())
            }
            assertStatus(HttpStatus.NOT_FOUND) {
                service.withdrawConsent(PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), "placement"), subject, "withdraw-missing", UUID.randomUUID())
            }
            val noActiveVerification = subject("subject-no-verification", institution, UUID.randomUUID())
            assertStatus(HttpStatus.FORBIDDEN) {
                service.withdrawConsent(PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), "placement"), noActiveVerification, "withdraw-unverified", UUID.randomUUID())
            }
            val consentId = UUID.randomUUID()
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    """
                    insert into privacy_consents(consent_id, institution_id, subject_ref, purpose, status, effective_at)
                    values (?, ?, ?, 'placement', 'GRANTED', now())
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, consentId)
                    statement.setObject(2, institution)
                    statement.setString(3, "subject-errors")
                    statement.executeUpdate()
                }
            }
            assertEquals(
                "COMPLETED",
                service.withdrawConsent(PrivacyDtos.ConsentWithdrawalCommand(institution, consentId, "placement"), subject, "withdraw-success", UUID.randomUUID()).status,
            )
            assertEquals(
                "DUPLICATE",
                service.withdrawConsent(PrivacyDtos.ConsentWithdrawalCommand(institution, consentId, "placement"), subject, "withdraw-success", UUID.randomUUID()).status,
            )
            assertStatus(HttpStatus.UNAUTHORIZED) {
                service.governance("privacy-holds", PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()), null, "reason", "auth-key", UUID.randomUUID())
            }
            assertStatus(HttpStatus.FORBIDDEN) {
                service.governance("privacy-holds", PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()), noMfa, "reason", "mfa-key", UUID.randomUUID())
            }
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.governance("unknown", PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()), admin, "reason", "unknown-key", UUID.randomUUID())
            }

            val rejectedRequest = service.submit(PrivacyOperations.RequestType.ACCESS, PrivacyDtos.RequestCommand(institution, verification), "reject-request", subject, UUID.randomUUID())
            assertStatus(HttpStatus.NOT_FOUND) {
                service.decide(UUID.randomUUID(), true, PrivacyDtos.AdminCommand(institution), admin, "reason", UUID.randomUUID(), "missing-decision")
            }
            val rejected = service.decide(rejectedRequest.requestId, false, PrivacyDtos.AdminCommand(institution), admin, "reason", UUID.randomUUID(), "reject-decision")
            assertEquals("REJECTED", rejected.status)
            assertEquals(
                "REJECTED",
                service.decide(rejectedRequest.requestId, false, PrivacyDtos.AdminCommand(institution), admin, "reason", UUID.randomUUID(), "reject-decision").status,
            )
            assertStatus(HttpStatus.CONFLICT) {
                service.decide(rejectedRequest.requestId, false, PrivacyDtos.AdminCommand(institution), admin, "reason", UUID.randomUUID(), "reject-decision-2")
            }
            assertStatus(HttpStatus.NOT_FOUND) {
                service.export(UUID.randomUUID(), PrivacyDtos.ExportCommand(institution, "JSON"), admin, "reason", "missing-export", UUID.randomUUID())
            }
            assertStatus(HttpStatus.NOT_FOUND) {
                service.export(rejectedRequest.requestId, PrivacyDtos.ExportCommand(institution, "JSON"), admin, "reason", "rejected-export", UUID.randomUUID())
            }
            assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
                service.export(rejectedRequest.requestId, PrivacyDtos.ExportCommand(institution, "XML"), admin, "reason", "bad-format", UUID.randomUUID())
            }

            val policy = mapOf(
                "policyId" to "runtime-policy",
                "purpose" to "privacy",
                "legalBases" to listOf("legal-obligation", "consent"),
                "noticeVersion" to "v2",
                "retentionClass" to "short",
                "consentRequired" to false,
                "active" to true,
            )
            service.governance("privacy-policies", PrivacyDtos.GovernanceCommand(institution, policy), admin, "policy review", "policy-key", UUID.randomUUID())
            assertEquals(
                "DUPLICATE",
                service.governance("privacy-policies", PrivacyDtos.GovernanceCommand(institution, policy), admin, "policy review", "policy-key", UUID.randomUUID()).status,
            )
            assertStatus(HttpStatus.FORBIDDEN) {
                service.governance(
                    "privacy-holds",
                    PrivacyDtos.GovernanceCommand(
                        institution,
                        mapOf("institutionId" to unconfiguredInstitution, "subjectRef" to "subject-errors", "reason" to "mismatch"),
                    ),
                    admin,
                    "hold review",
                    "hold-mismatch",
                    UUID.randomUUID(),
                )
            }
            assertStatus(HttpStatus.FORBIDDEN) {
                service.governance(
                    "privacy-breaches",
                    PrivacyDtos.GovernanceCommand(institution, mapOf("institutionId" to unconfiguredInstitution, "decision" to "notify")),
                    admin,
                    "breach review",
                    "breach-mismatch",
                    UUID.randomUUID(),
                )
            }
        }
    }

    @Test
    fun removesPrivateObjectWhenAuditCommitFails() {
        PostgreSQLContainer<Nothing>("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure().dataSource(postgres.jdbcUrl, postgres.username, postgres.password).load().migrate()
            val dataSource = PGSimpleDataSource().apply {
                setURL(postgres.jdbcUrl)
                user = postgres.username
                password = postgres.password
            }
            val institution = UUID.randomUUID()
            seedPolicy(dataSource, institution)
            val store = InMemoryPrivateArtifactStore()
            val service = PrivacyRuntimeService(dataSource, Clock.systemUTC(), "keycloak", store)
            val challenge = UUID.randomUUID()
            val subject = subject("subject-cleanup", institution, challenge)
            val admin = admin()
            val verification = service.verify(PrivacyDtos.VerificationCommand(institution, challenge), "cleanup-verification", subject, UUID.randomUUID()).verificationId
            val request = service.submit(PrivacyOperations.RequestType.ACCESS, PrivacyDtos.RequestCommand(institution, verification), "cleanup-request", subject, UUID.randomUUID())
            service.decide(request.requestId, true, PrivacyDtos.AdminCommand(institution), admin, "review", UUID.randomUUID(), "cleanup-approval")
            val secondChallenge = UUID.randomUUID()
            val secondSubject = subject("subject-cleanup-2", institution, secondChallenge)
            val secondVerification = service.verify(PrivacyDtos.VerificationCommand(institution, secondChallenge), "cleanup-verification-2", secondSubject, UUID.randomUUID()).verificationId
            val secondRequest = service.submit(PrivacyOperations.RequestType.ACCESS, PrivacyDtos.RequestCommand(institution, secondVerification), "cleanup-request-2", secondSubject, UUID.randomUUID())
            service.decide(secondRequest.requestId, true, PrivacyDtos.AdminCommand(institution), admin, "review", UUID.randomUUID(), "cleanup-approval-2")
            dataSource.connection.use { connection ->
                connection.prepareStatement("drop table privacy_audit").use { statement ->
                    statement.executeUpdate()
                }
            }
            assertStatus(HttpStatus.SERVICE_UNAVAILABLE) {
                service.export(request.requestId, PrivacyDtos.ExportCommand(institution, "JSON"), admin, "export", "cleanup-export", UUID.randomUUID())
            }
            assertEquals(0, store.size())
            val failingStore = FailingDeleteStore()
            val failingCleanup = PrivacyRuntimeService(dataSource, Clock.systemUTC(), "keycloak", failingStore)
            assertStatus(HttpStatus.SERVICE_UNAVAILABLE) {
                failingCleanup.export(secondRequest.requestId, PrivacyDtos.ExportCommand(institution, "JSON"), admin, "export", "cleanup-export-2", UUID.randomUUID())
            }
            assertEquals(1, failingStore.size())
            val failingPutStore = FailingPutStore()
            val failingPut = PrivacyRuntimeService(dataSource, Clock.systemUTC(), "keycloak", failingPutStore)
            assertStatus(HttpStatus.SERVICE_UNAVAILABLE) {
                failingPut.export(secondRequest.requestId, PrivacyDtos.ExportCommand(institution, "JSON"), admin, "export", "cleanup-export-3", UUID.randomUUID())
            }
            assertEquals(0, failingPutStore.size())
        }
    }

    private companion object {
        private fun assertStatus(expected: HttpStatus, action: Executable) {
            val exception = assertThrows(PrivacyRuntimeException::class.java, action)
            assertEquals(expected, exception.status)
        }

        private fun subject(subject: String, institutionId: UUID, challengeId: UUID): Authentication =
            Authentication.build(
                subject,
                emptyList(),
                mapOf(
                    "iss" to "https://issuer.example",
                    "mfa_assurance_source" to "keycloak",
                    "privacy_subject_verified" to "true",
                    "institution_id" to institutionId.toString(),
                    "privacy_challenge_id" to challengeId.toString(),
                    "privacy_verification_expires_at" to Instant.now().plusSeconds(3600).toString(),
                ),
            )

        private fun admin(): Authentication =
            Authentication.build(
                "admin",
                listOf("platform-super-admin"),
                mapOf(
                    "iss" to "https://issuer.example",
                    "mfa_assurance" to "MFA_RECENT",
                    "mfa_assurance_source" to "keycloak",
                ),
            )

        private fun admin(institutionId: UUID): Authentication =
            Authentication.build(
                "admin",
                listOf("platform-super-admin"),
                mapOf(
                    "iss" to "https://issuer.example",
                    "mfa_assurance" to "MFA_RECENT",
                    "mfa_assurance_source" to "keycloak",
                    "institution_id" to institutionId.toString(),
                ),
            )

        private fun adminWithoutMfa(institutionId: UUID): Authentication =
            Authentication.build(
                "admin",
                listOf("platform-super-admin"),
                mapOf("iss" to "https://issuer.example", "institution_id" to institutionId.toString()),
            )

        private fun seedPolicy(dataSource: PGSimpleDataSource, institutionId: UUID) {
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    """
                    insert into privacy_policies(policy_id, institution_id, purpose, legal_basis, notice_version,
                      retention_class, consent_required, active, recorded_at)
                    values ('default', ?, 'privacy', 'legal-obligation', 'v1', 'short', false, true, now())
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, institutionId)
                    statement.executeUpdate()
                }
            }
        }
    }

    private class FailingDeleteStore : PrivateArtifactStore {
        private val delegate = InMemoryPrivateArtifactStore()

        override fun put(artifactId: UUID, content: ByteArray, format: String) {
            delegate.put(artifactId, content, format)
        }

        override fun get(artifactId: UUID, format: String): ByteArray = delegate.get(artifactId, format)

        override fun delete(artifactId: UUID, format: String) {
            throw PrivacyRuntimeException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "PRIVACY_STORAGE_UNAVAILABLE",
                "private artifact storage unavailable",
            )
        }

        fun size(): Int = delegate.size()
    }

    private class FailingPutStore : PrivateArtifactStore {
        private val delegate = InMemoryPrivateArtifactStore()

        override fun put(artifactId: UUID, content: ByteArray, format: String) {
            delegate.put(artifactId, content, format)
            throw PrivacyRuntimeException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "PRIVACY_STORAGE_UNAVAILABLE",
                "private artifact storage unavailable",
            )
        }

        override fun get(artifactId: UUID, format: String): ByteArray = delegate.get(artifactId, format)

        override fun delete(artifactId: UUID, format: String) {
            delegate.delete(artifactId, format)
        }

        fun size(): Int = delegate.size()
    }
}
