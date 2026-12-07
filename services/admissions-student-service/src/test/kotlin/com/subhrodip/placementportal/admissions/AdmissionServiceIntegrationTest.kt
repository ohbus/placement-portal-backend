package com.subhrodip.placementportal.admissions

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.containers.PostgreSQLContainer
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

class AdmissionServiceIntegrationTest {
    @BeforeEach
    fun cleanDatabase() {
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    "truncate table application_transitions, application_verification_decisions, " +
                        "application_documents, outbox_events, audit_records, idempotency_records, applications, " +
                        "admission_cycles, document_references cascade",
                )
            }
        }
    }

    @Test
    fun createsAndSubmitsWithDurableDocumentsOutboxAndIdempotency() {
        val operator = operator(INSTITUTION)
        val cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-one"), "cycle-key-1", "admissions setup", UUID.randomUUID())
        val documentId = UUID.randomUUID()
        seedDocument(documentId, INSTITUTION, "applicant-1", "CLEAN", Instant.now().plusSeconds(3600))
        val command = ApplicationCommand(INSTITUTION, cycle.cycleId, PROGRAMME, "applicant-1", listOf(documentId))

        val submitted = service.submit(
            operator,
            command,
            "application-key-1",
            "application review",
            UUID.randomUUID(),
            "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
        )
        assertEquals("SUBMITTED", submitted.state)
        assertEquals(submitted, service.submit(operator, command, "application-key-1", "application review", UUID.randomUUID(), null))
        assertEquals(submitted, service.get(operator, INSTITUTION, submitted.applicationId, "application review"))

        dataSource.connection.use { connection ->
            connection.prepareStatement("select payload::text from outbox_events where event_key = ?").use { outbox ->
                connection.prepareStatement("select count(*) from application_documents where application_id = ?").use { links ->
                    outbox.setString(1, submitted.applicationId.toString())
                    outbox.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertTrue(result.getString(1).contains("student.application.submitted"))
                        assertTrue(result.getString(1).contains(submitted.applicationId.toString()))
                        assertNotNull(Instant.parse(ObjectMapper().readTree(result.getString(1)).get("time").textValue()))
                    }
                    links.setObject(1, submitted.applicationId)
                    links.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals(1, result.getInt(1))
                    }
                }
            }
        }
    }

    @Test
    fun documentScanEventsProjectPrivacySafeReferencesIdempotently() {
        val documentId = UUID.randomUUID()
        val eventId = UUID.randomUUID()
        val ownerHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val expiresAt = Instant.now().plusSeconds(3600).toString()
        val event = "{\"specversion\":\"1.0\",\"schemaVersion\":\"v1\",\"id\":\"$eventId\"," +
            "\"type\":\"document.scan.completed\",\"data\":{" +
            "\"documentId\":\"$documentId\",\"institutionId\":\"$INSTITUTION\"," +
            "\"scanStatus\":\"AVAILABLE\",\"ownerHash\":\"$ownerHash\"," +
            "\"expiresAt\":\"$expiresAt\"}}"

        val projection = DocumentReferenceProjection(dataSource, ObjectMapper())
        projection.consume(event)
        projection.consume(event)

        dataSource.connection.use { connection ->
            connection.prepareStatement("select applicant_reference, applicant_reference_hash, scan_status from document_references where document_id = ?").use { query ->
                query.setObject(1, documentId)
                query.executeQuery().use { rows ->
                    assertTrue(rows.next())
                    assertEquals("event-projection", rows.getString("applicant_reference"))
                    assertEquals(ownerHash, rows.getString("applicant_reference_hash"))
                    assertEquals("CLEAN", rows.getString("scan_status"))
                    assertFalse(rows.next())
                }
            }
        }
    }

    @Test
    fun lifecycleCoversVerificationInformationOfferAcceptWithdrawAndReject() {
        val operator = operator(INSTITUTION)
        val cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-two"), "cycle-key-2", "setup", UUID.randomUUID())

        var first = submit(operator, cycle, "applicant-2", "submit-2")
        val selfServiceApplicant = applicant("applicant-self", INSTITUTION)
        val selfSubmitted = service.submit(
            selfServiceApplicant,
            ApplicationCommand(INSTITUTION, cycle.cycleId, PROGRAMME, "applicant-self", emptyList()),
            "submit-self",
            null,
            UUID.randomUUID(),
            null,
        )
        assertEquals("SUBMITTED", selfSubmitted.state)
        val studentSubmitted = service.submit(
            Authentication.build(
                "applicant-student",
                listOf("student"),
                mapOf("iss" to "https://issuer.example", "institution_id" to INSTITUTION.toString(), "verified_self_service" to "true"),
            ),
            ApplicationCommand(INSTITUTION, cycle.cycleId, PROGRAMME, "applicant-student", null),
            "submit-student",
            null,
            UUID.randomUUID(),
            "",
        )
        assertEquals("SUBMITTED", studentSubmitted.state)
        val mixedRoles = service.submit(
            Authentication.build(
                "operator-mixed",
                listOf("applicant", "institution-operator"),
                mapOf("iss" to "https://issuer.example", "institution_id" to INSTITUTION.toString(), "authorization_projection_fresh" to "true"),
            ),
            ApplicationCommand(INSTITUTION, cycle.cycleId, PROGRAMME, "applicant-mixed", emptyList()),
            "submit-mixed",
            "reason",
            UUID.randomUUID(),
            null,
        )
        assertEquals("SUBMITTED", mixedRoles.state)
        first = service.transition(operator, first.applicationId, transition(INSTITUTION, "START_REVIEW", null, "verified"), "transition-2a", "verified", UUID.randomUUID())
        first = service.transition(operator, first.applicationId, transition(INSTITUTION, "REQUEST_INFORMATION", listOf("transcript"), "need transcript"), "transition-2b", "need transcript", UUID.randomUUID())
        first = service.transition(operator, first.applicationId, transition(INSTITUTION, "RESUBMIT", emptyList(), "resubmitted"), "transition-2c", "resubmitted", UUID.randomUUID())
        first = service.transition(operator, first.applicationId, transition(INSTITUTION, "WAITLIST", emptyList(), "wait"), "transition-2d", "wait", UUID.randomUUID())
        first = service.transition(operator, first.applicationId, transition(INSTITUTION, "OFFER", emptyList(), "offer"), "transition-2e", "offer", UUID.randomUUID())
        assertEquals("OFFERED", first.state)
        first = service.transition(operator, first.applicationId, transition(INSTITUTION, "ACCEPT", emptyList(), "accept"), "transition-2f", "accept", UUID.randomUUID())
        assertEquals("ACCEPTED", first.state)
        first = service.transition(operator, first.applicationId, transition(INSTITUTION, "WITHDRAW", emptyList(), "withdraw"), "transition-2g", "withdraw", UUID.randomUUID())
        assertEquals("WITHDRAWN", first.state)

        var second = submit(operator, cycle, "applicant-3", "submit-3")
        assertEquals(second, service.get(applicant("applicant-3", INSTITUTION), INSTITUTION, second.applicationId, null))
        service.transition(operator, second.applicationId, transition(INSTITUTION, "START_REVIEW", null, "verified"), "transition-3a", "verified", UUID.randomUUID())
        second = service.transition(operator, second.applicationId, transition(INSTITUTION, "OFFER", null, "offer"), "transition-3b", "offer", UUID.randomUUID())
        val applicant = applicant("applicant-3", INSTITUTION)
        second = service.transition(applicant, second.applicationId, transition(INSTITUTION, "ACCEPT", null, "accept"), "transition-3c", null, UUID.randomUUID())
        second = service.transition(applicant, second.applicationId, transition(INSTITUTION, "WITHDRAW", null, "withdraw"), "transition-3d", null, UUID.randomUUID())
        assertEquals("WITHDRAWN", second.state)

        var rejected = submit(operator, cycle, "applicant-4", "submit-4")
        service.transition(operator, rejected.applicationId, transition(INSTITUTION, "START_REVIEW", null, "verified"), "transition-4a", "verified", UUID.randomUUID())
        rejected = service.transition(operator, rejected.applicationId, transition(INSTITUTION, "REJECT", null, "reject"), "transition-4b", "reject", UUID.randomUUID())
        assertEquals("REJECTED", rejected.state)

        assertThrows(AdmissionException::class.java) { AdmissionService.nextState("REJECTED", "WITHDRAW") }
        assertThrows(AdmissionException::class.java) { AdmissionService.nextState("WITHDRAWN", "WITHDRAW") }
        assertThrows(AdmissionException::class.java) { AdmissionService.nextState("SUBMITTED", "RESUBMIT") }
        assertThrows(AdmissionException::class.java) { AdmissionService.nextState("SUBMITTED", "WAITLIST") }
        assertThrows(AdmissionException::class.java) { AdmissionService.nextState("SUBMITTED", "REJECT") }
        assertThrows(AdmissionException::class.java) { AdmissionService.nextState("SUBMITTED", "UNKNOWN") }
    }

    @Test
    fun validatesInvalidTransitionsAndVerifiedOfferRequirement() {
        val operator = operator(INSTITUTION)
        val cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-three"), "cycle-key-3", "setup", UUID.randomUUID())
        val application = submit(operator, cycle, "applicant-5", "submit-5")

        assertThrows(AdmissionException::class.java) {
            service.transition(operator, application.applicationId, transition(INSTITUTION, "OFFER", null, "offer"), "transition-5a", "offer", UUID.randomUUID())
        }
        assertThrows(AdmissionException::class.java) {
            service.transition(operator, application.applicationId, transition(INSTITUTION, "START_REVIEW", null, null), "transition-5b", null, UUID.randomUUID())
        }
        assertThrows(AdmissionException::class.java) {
            service.transition(operator, application.applicationId, transition(INSTITUTION, "REQUEST_INFORMATION", emptyList(), "missing"), "transition-5c", "missing", UUID.randomUUID())
        }
        assertThrows(AdmissionException::class.java) {
            service.transition(operator, application.applicationId, transition(INSTITUTION, "NOT_AN_ACTION", null, "bad"), "transition-5d", "bad", UUID.randomUUID())
        }

        service.transition(operator, application.applicationId, transition(INSTITUTION, "START_REVIEW", null, "verified"), "transition-5e", "verified", UUID.randomUUID())
        assertThrows(AdmissionException::class.java) {
            service.transition(operator, application.applicationId, transition(INSTITUTION, "REQUEST_INFORMATION", null, "missing"), "transition-5f", "missing", UUID.randomUUID())
        }
    }

    @Test
    fun retriesReturnIdempotentResultsAfterLifecycleDependenciesChange() {
        val operator = operator(INSTITUTION)
        val cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-retry"), "cycle-retry-key", "setup", UUID.randomUUID())
        val application = submit(operator, cycle, "retry-applicant", "retry-submit-key")
        val review = transition(INSTITUTION, "START_REVIEW", null, "review")

        val reviewed = service.transition(operator, application.applicationId, review, "retry-transition-key", "review", UUID.randomUUID())
        assertEquals("UNDER_REVIEW", reviewed.state)
        assertEquals(reviewed, service.transition(operator, application.applicationId, review, "retry-transition-key", "review", UUID.randomUUID()))

        val submittedBeforeClose = service.submit(
            operator,
            ApplicationCommand(INSTITUTION, cycle.cycleId, PROGRAMME, "retry-applicant-2", emptyList()),
            "retry-submit-key-2",
            "submit",
            UUID.randomUUID(),
            null,
        )

        dataSource.connection.use { connection ->
            connection.prepareStatement("update admission_cycles set status = 'CLOSED' where cycle_id = ?").use { update ->
                update.setObject(1, cycle.cycleId)
                update.executeUpdate()
            }
        }
        assertEquals(
            submittedBeforeClose,
            service.submit(
                operator,
                ApplicationCommand(INSTITUTION, cycle.cycleId, PROGRAMME, "retry-applicant-2", emptyList()),
                "retry-submit-key-2",
                "submit",
                UUID.randomUUID(),
                null,
            ),
        )
    }

    @Test
    fun rejectsMalformedCommandsAndMissingResources() {
        val operator = operator(INSTITUTION)
        val now = Instant.now()
        assertThrows(AdmissionException::class.java) { service.createCycle(operator, null, "bad-key-1", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.createCycle(operator, AdmissionCycleCommand(null, "name", now, now.plusSeconds(1)), "bad-key-1a", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.createCycle(operator, AdmissionCycleCommand(INSTITUTION, null, now, now.plusSeconds(1)), "bad-key-1b", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.createCycle(operator, AdmissionCycleCommand(INSTITUTION, "", now, now.plusSeconds(1)), "bad-key-2", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.createCycle(operator, AdmissionCycleCommand(INSTITUTION, "x".repeat(201), now, now.plusSeconds(1)), "bad-key-2a", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.createCycle(operator, AdmissionCycleCommand(INSTITUTION, "name", null, now.plusSeconds(1)), "bad-key-2b", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.createCycle(operator, AdmissionCycleCommand(INSTITUTION, "name", now, null), "bad-key-2c", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.createCycle(operator, AdmissionCycleCommand(INSTITUTION, "name", now, now), "bad-key-3", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.createCycle(operator, cycleCommand(INSTITUTION, "name"), "short", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.createCycle(operator, cycleCommand(INSTITUTION, "name"), null, "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.createCycle(operator, cycleCommand(INSTITUTION, "name"), "x".repeat(129), "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.submit(operator, null, "submit-invalid", "reason", UUID.randomUUID(), null) }
        assertThrows(AdmissionException::class.java) { service.submit(operator, ApplicationCommand(INSTITUTION, UUID.randomUUID(), PROGRAMME, "bad reference!", emptyList()), "submit-invalid-2", "reason", UUID.randomUUID(), null) }
        assertThrows(AdmissionException::class.java) { service.submit(operator, ApplicationCommand(null, UUID.randomUUID(), PROGRAMME, "applicant", emptyList()), "submit-invalid-3", "reason", UUID.randomUUID(), null) }
        assertThrows(AdmissionException::class.java) { service.submit(operator, ApplicationCommand(INSTITUTION, null, PROGRAMME, "applicant", emptyList()), "submit-invalid-4", "reason", UUID.randomUUID(), null) }
        assertThrows(AdmissionException::class.java) { service.submit(operator, ApplicationCommand(INSTITUTION, UUID.randomUUID(), null, "applicant", emptyList()), "submit-invalid-5", "reason", UUID.randomUUID(), null) }
        assertThrows(AdmissionException::class.java) { service.submit(operator, ApplicationCommand(INSTITUTION, UUID.randomUUID(), PROGRAMME, null, emptyList()), "submit-invalid-6", "reason", UUID.randomUUID(), null) }
        assertThrows(AdmissionException::class.java) { service.get(operator, null, UUID.randomUUID(), "reason") }
        assertThrows(AdmissionException::class.java) { service.get(operator, INSTITUTION, UUID.randomUUID(), "reason") }
        assertThrows(AdmissionException::class.java) { service.transition(operator, UUID.randomUUID(), null, "transition-invalid", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.transition(operator, null, transition(INSTITUTION, "ACCEPT", null, "reason"), "transition-invalid-2", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.transition(operator, UUID.randomUUID(), ApplicationTransitionCommand(null, "ACCEPT", null, "reason"), "transition-invalid-3", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.transition(operator, UUID.randomUUID(), ApplicationTransitionCommand(INSTITUTION, null, null, "reason"), "transition-invalid-4", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.transition(operator, UUID.randomUUID(), ApplicationTransitionCommand(INSTITUTION, "", null, "reason"), "transition-invalid-5", "reason", UUID.randomUUID()) }

        val cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-malformed"), "cycle-malformed", "setup", UUID.randomUUID())
        service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-null-correlation"), "cycle-null-correlation", "setup", null)
        assertThrows(AdmissionException::class.java) {
            service.submit(null, ApplicationCommand(INSTITUTION, cycle.cycleId, PROGRAMME, "anonymous", emptyList()), "anonymous-submit", "reason", UUID.randomUUID(), null)
        }
        val placeholderCommand = cycleCommand(INSTITUTION, "placeholder")
        service.createCycle(operator, placeholderCommand, "placeholder-key", "reason", UUID.randomUUID())
        dataSource.connection.use { connection ->
            connection.prepareStatement("update idempotency_records set result_json = '{}'::jsonb where operation = ? and institution_id = ? and idempotency_key = ?").use { update ->
                update.setString(1, "admissions.create-cycle")
                update.setObject(2, INSTITUTION)
                update.setString(3, "placeholder-key")
                update.executeUpdate()
            }
        }
        assertThrows(AdmissionException::class.java) { service.createCycle(operator, placeholderCommand, "placeholder-key", "reason", UUID.randomUUID()) }
        val application = submit(operator, cycle, "applicant-malformed", "submit-malformed")
        assertThrows(AdmissionException::class.java) {
            service.submit(operator, ApplicationCommand(INSTITUTION, cycle.cycleId, PROGRAMME, "applicant-invalid-key", emptyList()), "short", "reason", UUID.randomUUID(), null)
        }
        assertThrows(AdmissionException::class.java) {
            service.transition(applicant("applicant-malformed", INSTITUTION), application.applicationId, transition(INSTITUTION, "START_REVIEW", null, "no"), "transition-self-denied", null, UUID.randomUUID())
        }
        assertThrows(AdmissionException::class.java) {
            service.transition(operator, application.applicationId, transition(INSTITUTION, "ACCEPT", null, "accept"), "transition-accept", "accept", UUID.randomUUID())
        }
        assertThrows(AdmissionException::class.java) {
            service.transition(operator, UUID.randomUUID(), transition(INSTITUTION, "ACCEPT", null, "accept"), "transition-missing", "accept", UUID.randomUUID())
        }
        dataSource.connection.use { connection ->
            connection.prepareStatement("update admission_cycles set status = 'CLOSED' where cycle_id = ?").use { update ->
                update.setObject(1, cycle.cycleId)
                update.executeUpdate()
            }
        }
        assertThrows(AdmissionException::class.java) { submit(operator, cycle, "closed-applicant", "closed-submit") }
        val expiredCycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-expired"), "cycle-expired", "setup", UUID.randomUUID())
        dataSource.connection.use { connection ->
            connection.prepareStatement("update admission_cycles set opens_at = now() - interval '2 hours', closes_at = now() - interval '1 hour' where cycle_id = ?").use { update ->
                update.setObject(1, expiredCycle.cycleId)
                update.executeUpdate()
            }
        }
        assertThrows(AdmissionException::class.java) { submit(operator, expiredCycle, "expired-applicant", "expired-submit") }
        assertThrows(AdmissionException::class.java) { service.get(applicant("missing-applicant", INSTITUTION), INSTITUTION, UUID.randomUUID(), null) }
        assertThrows(AdmissionException::class.java) {
            service.submit(operator, ApplicationCommand(INSTITUTION, expiredCycle.cycleId, PROGRAMME, "applicant-null-docs", null), "expired-null-docs", "reason", null, "")
        }
        assertEquals(
            AdmissionError.INVALID_REQUEST,
            assertThrows(AdmissionException::class.java) {
                service.submit(operator, ApplicationCommand(INSTITUTION, expiredCycle.cycleId, PROGRAMME, "applicant-bad-trace", null), "bad-trace-submit", "reason", UUID.randomUUID(), "invalid-traceparent")
            }.error(),
        )
        assertEquals(
            AdmissionError.INVALID_REQUEST,
            assertThrows(AdmissionException::class.java) {
                service.enrol(operator, EnrolmentCommand(UUID.randomUUID(), INSTITUTION, INSTITUTION, INSTITUTION), "bad-trace-enrol", "reason", UUID.randomUUID(), "invalid-traceparent")
            }.error(),
        )
    }

    @Test
    fun rejectsDocumentOwnershipAndIdempotencyConflicts() {
        val operator = operator(INSTITUTION)
        val cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-four"), "cycle-key-4", "setup", UUID.randomUUID())
        val changed = cycleCommand(INSTITUTION, "cycle-changed")
        assertThrows(AdmissionException::class.java) { service.createCycle(operator, changed, "cycle-key-4", "setup", UUID.randomUUID()) }

        val wrongTenant = UUID.randomUUID()
        val wrongApplicant = UUID.randomUUID()
        val quarantined = UUID.randomUUID()
        val expired = UUID.randomUUID()
        seedDocument(wrongTenant, OTHER_INSTITUTION, "applicant-6", "CLEAN", Instant.now().plusSeconds(3600))
        seedDocument(wrongApplicant, INSTITUTION, "other-applicant", "CLEAN", Instant.now().plusSeconds(3600))
        seedDocument(quarantined, INSTITUTION, "applicant-6", "QUARANTINED", Instant.now().plusSeconds(3600))
        seedDocument(expired, INSTITUTION, "applicant-6", "CLEAN", Instant.now().minusSeconds(1))
        assertThrows(AdmissionException::class.java) { submitWithDocuments(operator, cycle, "applicant-6", "bad-tenant", listOf(wrongTenant)) }
        assertThrows(AdmissionException::class.java) { submitWithDocuments(operator, cycle, "applicant-6", "bad-applicant", listOf(wrongApplicant)) }
        assertThrows(AdmissionException::class.java) { submitWithDocuments(operator, cycle, "applicant-6", "bad-scan", listOf(quarantined)) }
        assertThrows(AdmissionException::class.java) { submitWithDocuments(operator, cycle, "applicant-6", "expired", listOf(expired)) }
        assertThrows(AdmissionException::class.java) { submitWithDocuments(operator, cycle, "applicant-6", "missing", listOf(UUID.randomUUID())) }
        assertThrows(AdmissionException::class.java) { submitWithDocuments(operator, cycle, "applicant-6", "duplicate", listOf(wrongTenant, wrongTenant)) }
        val nullDocument = mutableListOf<UUID?>(null)
        assertThrows(AdmissionException::class.java) { submitWithDocuments(operator, cycle, "applicant-6", "null-document", nullDocument) }
        val tooManyDocuments = List(51) { UUID.randomUUID() }
        assertThrows(AdmissionException::class.java) { submitWithDocuments(operator, cycle, "applicant-6", "too-many", tooManyDocuments) }
    }

    @Test
    fun locksDocumentProjectionSoConcurrentQuarantineCannotPassValidation() {
        val operator = operator(INSTITUTION)
        val cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-lock"), "cycle-key-lock", "setup", UUID.randomUUID())
        val documentId = UUID.randomUUID()
        seedDocument(documentId, INSTITUTION, "applicant-lock", "CLEAN", Instant.now().plusSeconds(3600))

        dataSource.connection.use { updater ->
            updater.autoCommit = false
            updater.prepareStatement("select document_id from document_references where document_id = ? for update").use { lock ->
                lock.setObject(1, documentId)
                lock.executeQuery().use { result ->
                    assertTrue(result.next())
                }
            }
            val executor = Executors.newSingleThreadExecutor()
            try {
                val submission = executor.submit<AdmissionApplication> {
                    submitWithDocuments(operator, cycle, "applicant-lock", "submit-lock", listOf(documentId))
                }
                updater.prepareStatement("update document_references set scan_status = 'QUARANTINED' where document_id = ?").use { quarantine ->
                    quarantine.setObject(1, documentId)
                    quarantine.executeUpdate()
                }
                updater.commit()
                val failure = assertThrows(ExecutionException::class.java) { submission.get(5, TimeUnit.SECONDS) }
                assertEquals(AdmissionError.ACCESS_DENIED, (failure.cause as AdmissionException).error())
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun authorizationFailsClosedForMissingOrStaleAuthority() {
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireOperator(null, INSTITUTION, "reason") }
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireOperator(operator(INSTITUTION, false), INSTITUTION, "reason") }
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireOperator(operator(OTHER_INSTITUTION), INSTITUTION, "reason") }
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireOperator(operator(INSTITUTION), null, "reason") }
        assertThrows(AdmissionException::class.java) {
            AdmissionAuthorization.requireOperator(
                Authentication.build("operator", listOf("other"), mapOf("iss" to "issuer", "authorization_projection_fresh" to "true")),
                INSTITUTION,
                "reason",
            )
        }
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireOperator(superAdmin("MFA_RECENT"), INSTITUTION, null) }
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireOperator(superAdmin("MFA_RECENT"), INSTITUTION, "") }
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireOperator(superAdmin("MFA_STALE"), INSTITUTION, "reason") }
        assertThrows(AdmissionException::class.java) {
            AdmissionAuthorization.requireOperator(Authentication.build("operator", emptyList(), mapOf("iss" to "issuer")), INSTITUTION, "reason")
        }
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireSelfService(null, INSTITUTION, "applicant") }
        assertThrows(AdmissionException::class.java) {
            AdmissionAuthorization.requireSelfService(Authentication.build("", emptyList(), mapOf("iss" to "issuer")), INSTITUTION, "applicant")
        }
        assertThrows(AdmissionException::class.java) {
            AdmissionAuthorization.requireSelfService(Authentication.build("subject", emptyList(), emptyMap()), INSTITUTION, "applicant")
        }
        assertThrows(AdmissionException::class.java) {
            AdmissionAuthorization.requireSelfService(Authentication.build("subject", emptyList(), mapOf("iss" to "")), INSTITUTION, "applicant")
        }
        val nullSubject = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(Authentication::class.java),
            InvocationHandler { _, method, _ ->
                when (method.name) {
                    "getName" -> null
                    "getAttributes" -> mapOf("iss" to "issuer")
                    else -> emptyList<String>()
                }
            },
        ) as Authentication
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireSelfService(nullSubject, INSTITUTION, "applicant") }
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireSelfService(applicant("other", INSTITUTION), INSTITUTION, "applicant") }
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireSelfService(applicant("applicant", OTHER_INSTITUTION), INSTITUTION, "applicant") }
        assertThrows(AdmissionException::class.java) {
            AdmissionAuthorization.requireSelfService(
                Authentication.build("applicant", listOf("applicant"), mapOf("iss" to "https://issuer.example", "verified_self_service" to "true")),
                INSTITUTION,
                "applicant",
            )
        }
        assertThrows(AdmissionException::class.java) {
            AdmissionAuthorization.requireSelfService(
                Authentication.build("applicant", listOf("applicant"), mapOf("iss" to "https://issuer.example", "institution_id" to INSTITUTION.toString())),
                INSTITUTION,
                "applicant",
            )
        }
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireSelfService(applicantWithClaim("subject", "other-applicant", INSTITUTION), INSTITUTION, "applicant") }
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireSelfService(applicant("applicant", INSTITUTION, false), INSTITUTION, "applicant") }
        assertThrows(AdmissionException::class.java) { AdmissionAuthorization.requireSelfService(applicant("applicant", INSTITUTION), null, "applicant") }
        AdmissionAuthorization.requireOperator(operator(INSTITUTION), INSTITUTION, "reason")
        AdmissionAuthorization.requireOperator(superAdmin("MFA_RECENT"), INSTITUTION, "reason")
        AdmissionAuthorization.requireSelfService(applicant("applicant", INSTITUTION), INSTITUTION, "applicant")
        AdmissionAuthorization.requireSelfService(applicantWithClaim("subject", "applicant", INSTITUTION), INSTITUTION, "applicant")
    }

    @Test
    fun controllerMapsGovernedErrorsAndUnexpectedFailures() {
        val controller = AdmissionController(service)
        val operator = operator(INSTITUTION)
        val created = controller.createCycle(operator, "controller-cycle", "reason", UUID.randomUUID().toString(), cycleCommand(INSTITUTION, "controller"))
        assertEquals(HttpStatus.CREATED, created.status)
        val controllerCycle = created.getBody(AdmissionCycle::class.java).orElseThrow()
        val controllerApplication = submit(operator, controllerCycle, "controller-applicant", "controller-app")
        val fetched = controller.get(operator, controllerApplication.applicationId, "reason", UUID.randomUUID().toString())
        assertEquals(HttpStatus.OK, fetched.status)
        val invalid = controller.createCycle(operator(INSTITUTION), "controller-invalid", "reason", "not-a-uuid", cycleCommand(INSTITUTION, "x"))
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, invalid.status)
        val denied = controller.get(Authentication.build("operator", listOf("institution-operator"), mapOf("iss" to "issuer")), UUID.randomUUID(), null, null)
        assertEquals(HttpStatus.FORBIDDEN, denied.status)
        val malformedTenant = controller.get(
            Authentication.build("operator", listOf("institution-operator"), mapOf("iss" to "issuer", "institution_id" to "bad")),
            UUID.randomUUID(),
            null,
            null,
        )
        assertEquals(HttpStatus.FORBIDDEN, malformedTenant.status)
        val invalidSubmit = controller.submit(
            operator(INSTITUTION),
            "controller-submit",
            "reason",
            UUID.randomUUID().toString(),
            null,
            ApplicationCommand(null, null, null, null, null),
        )
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, invalidSubmit.status)
        val invalidTransition = controller.transition(
            operator(INSTITUTION),
            UUID.randomUUID(),
            "controller-transition",
            "reason",
            UUID.randomUUID().toString(),
            ApplicationTransitionCommand(null, null, null, null),
        )
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, invalidTransition.status)
        val invalidEnrolment = controller.enrol(
            operator,
            "controller-enrolment",
            "reason",
            UUID.randomUUID().toString(),
            EnrolmentCommand(null, null, null, null),
        )
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, invalidEnrolment.status)
        val exploding = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(Authentication::class.java),
            InvocationHandler { _, method, _ ->
                when (method.name) {
                    "getAttributes" -> throw IllegalStateException("synthetic failure")
                    "getName" -> "operator"
                    else -> method.defaultValue
                }
            },
        ) as Authentication
        val unexpected = controller.get(exploding, UUID.randomUUID(), null, null)
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, unexpected.status)
    }

    @Test
    fun validatesEventEnvelopeAndValueRecords() {
        val event = validEvent()
        AdmissionService.validateApplicationSubmittedEvent(event)
        val invalidTraceparent = validEvent()
        invalidTraceparent["traceparent"] = "not-valid"
        assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(invalidTraceparent) }
        val invalidData = validEvent()
        invalidData["data"] = linkedMapOf(
            "applicationId" to UUID.randomUUID(),
            "institutionId" to UUID.randomUUID(),
            "cycleId" to UUID.randomUUID(),
            "programmeId" to UUID.randomUUID(),
            "extra" to "field",
        )
        assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(invalidData) }
        val extraApplicationEnvelope = validEvent()
        extraApplicationEnvelope["unexpected"] = "field"
        assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(extraApplicationEnvelope) }
        assertInvalidEvent("specversion", "2.0")
        assertInvalidEvent("type", "wrong.type")
        assertInvalidEvent("source", "wrong-source")
        assertInvalidEvent("id", "not-a-uuid")
        assertInvalidEvent("time", "not-an-instant")
        assertInvalidEvent("aggregateId", "not-a-uuid")
        assertInvalidEvent("institutionId", "not-a-uuid")
        assertInvalidEvent("actorId", 42)
        assertInvalidEvent("actorId", "")
        assertInvalidEvent("correlationId", "not-a-uuid")
        assertInvalidEvent("causationId", "not-a-uuid")
        assertInvalidEvent("schemaVersion", "v2")
        assertInvalidEvent("datacontenttype", "text/plain")
        assertInvalidEvent("dataschema", "wrong-schema")
        assertInvalidEvent("subject", "wrong-subject")
        val missingPrivacy = validEvent()
        missingPrivacy["privacy"] = mapOf("purpose" to "admissions")
        assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(missingPrivacy) }
        assertInvalidEvent("privacy", "not-a-map")
        assertInvalidEvent("data", "not-a-map")

        val now = Instant.now()
        val cycleCommand = AdmissionCycleCommand(INSTITUTION, "name", now, now.plusSeconds(10))
        val cycle = AdmissionCycle(UUID.randomUUID(), INSTITUTION, "name", now, now.plusSeconds(10), "OPEN")
        val applicationCommand = ApplicationCommand(INSTITUTION, cycle.cycleId, PROGRAMME, "applicant", emptyList())
        val transition = ApplicationTransitionCommand(INSTITUTION, "ACCEPT", emptyList(), "reason")
        val application = AdmissionApplication(UUID.randomUUID(), INSTITUTION, cycle.cycleId, PROGRAMME, "SUBMITTED", emptyList(), now, now)
        assertEquals(INSTITUTION, cycleCommand.institutionId)
        assertEquals("OPEN", cycle.status)
        assertEquals("applicant", applicationCommand.applicantReference)
        assertEquals("ACCEPT", transition.action)
        assertEquals("SUBMITTED", application.state)
        assertNotNull(AdmissionException(AdmissionError.UNEXPECTED).error())
    }

    @Test
    fun mapsCorruptStoredApplicationJsonToDatabaseUnavailable() {
        val operator = operator(INSTITUTION)
        val cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-corrupt"), "cycle-corrupt", "setup", UUID.randomUUID())
        val application = submit(operator, cycle, "corrupt-applicant", "submit-corrupt")
        dataSource.connection.use { connection ->
            connection.prepareStatement("update applications set requested_items = '42'::jsonb where application_id = ?").use { update ->
                update.setObject(1, application.applicationId)
                update.executeUpdate()
            }
        }
        assertThrows(AdmissionException::class.java) { service.get(operator, INSTITUTION, application.applicationId, "reason") }
    }

    @Test
    fun enrolsAcceptedApplicationExactlyOnceWithStableStudentAndEvent() {
        val operator = operator(INSTITUTION)
        val cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-enrol"), "cycle-enrol", "setup", UUID.randomUUID())
        val application = submit(operator, cycle, "enrol-applicant", "submit-enrol")
        val traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        service.transition(operator, application.applicationId, transition(INSTITUTION, "START_REVIEW", null, "verified"), "review-enrol", "verified", UUID.randomUUID(), traceparent)
        service.transition(operator, application.applicationId, transition(INSTITUTION, "OFFER", null, "offer"), "offer-enrol", "offer", UUID.randomUUID())
        service.transition(operator, application.applicationId, transition(INSTITUTION, "ACCEPT", null, "accept"), "accept-enrol", "accept", UUID.randomUUID())

        val command = EnrolmentCommand(application.applicationId, INSTITUTION, INSTITUTION, INSTITUTION)
        val first = service.enrol(operator, command, "enrol-key", "enrol applicant", UUID.randomUUID(), traceparent)
        assertEquals("ENROLLED", first.status)
        assertEquals(first, service.enrol(operator, command, "enrol-key", "enrol applicant", UUID.randomUUID()))
        assertEquals(first, service.enrol(operator, command, "enrol-key-second", "enrol applicant", UUID.randomUUID()))
        val withdrawn = service.transition(
            operator,
            application.applicationId,
            transition(INSTITUTION, "WITHDRAW", null, "withdraw after enrolment"),
            "withdraw-after-enrolment",
            "withdraw after enrolment",
            UUID.randomUUID(),
        )
        assertEquals("WITHDRAWN", withdrawn.state)
        assertEquals(first, service.enrol(operator, command, "enrol-key", "enrol applicant", UUID.randomUUID()))
        val controllerResult = AdmissionController(service).enrol(operator, "enrol-key", "enrol applicant", UUID.randomUUID().toString(), command)
        assertEquals(HttpStatus.CREATED, controllerResult.status)

        dataSource.connection.use { connection ->
            connection.prepareStatement("select count(*) from students where source_application_id = ?").use { students ->
                connection.prepareStatement("select count(*) from application_student_links where application_id = ?").use { links ->
                    connection.prepareStatement("select count(*) from enrolments where application_id = ?").use { enrolments ->
                        connection.prepareStatement("select count(*), min(payload::text), min(traceparent) from outbox_events where topic = 'student.enrolled.v1' and event_key = ?").use { events ->
                            connection.prepareStatement("select traceparent from audit_records where action = 'admissions.transition-application' and target_id = ? order by created_at limit 1").use { audit ->
                                students.setObject(1, application.applicationId)
                                links.setObject(1, application.applicationId)
                                enrolments.setObject(1, application.applicationId)
                                events.setString(1, first.studentId.toString())
                                audit.setObject(1, application.applicationId)
                                students.executeQuery().use { result ->
                                    assertTrue(result.next())
                                    assertEquals(1, result.getInt(1))
                                }
                                links.executeQuery().use { result ->
                                    assertTrue(result.next())
                                    assertEquals(1, result.getInt(1))
                                }
                                enrolments.executeQuery().use { result ->
                                    assertTrue(result.next())
                                    assertEquals(1, result.getInt(1))
                                }
                                events.executeQuery().use { result ->
                                    assertTrue(result.next())
                                    assertEquals(1, result.getInt(1))
                                    assertTrue(result.getString(2).contains("student.enrolled"))
                                    assertTrue(result.getString(2).contains(first.studentId.toString()))
                                    assertTrue(result.getString(2).contains(traceparent))
                                    assertEquals(first.enrolledAt, Instant.parse(ObjectMapper().readTree(result.getString(2)).get("time").textValue()))
                                    assertEquals(traceparent, result.getString(3))
                                    assertFalse(result.getString(2).contains("enrol-applicant"))
                                }
                                audit.executeQuery().use { result ->
                                    assertTrue(result.next())
                                    assertEquals(traceparent, result.getString(1))
                                }
                            }
                        }
                    }
                }
            }
        }
        assertThrows(AdmissionException::class.java) {
            service.enrol(operator, EnrolmentCommand(UUID.randomUUID(), INSTITUTION, INSTITUTION, INSTITUTION), "enrol-key", "enrol applicant", UUID.randomUUID())
        }
        dataSource.connection.use { connection ->
            connection.prepareStatement("update idempotency_records set result_json = '{}'::jsonb where operation = ? and institution_id = ? and idempotency_key = ?").use { update ->
                update.setString(1, "admissions.enrol")
                update.setObject(2, INSTITUTION)
                update.setString(3, "enrol-key-second")
                update.executeUpdate()
            }
        }
        assertThrows(AdmissionException::class.java) { service.enrol(operator, command, "enrol-key-second", "enrol applicant", UUID.randomUUID()) }
    }

    @Test
    fun enrolmentRequiresAcceptedApplicationAndScopedFreshAuthority() {
        val operator = operator(INSTITUTION)
        val cycle = service.createCycle(operator, cycleCommand(INSTITUTION, "cycle-enrol-denied"), "cycle-enrol-denied", "setup", UUID.randomUUID())
        val application = submit(operator, cycle, "not-accepted", "submit-not-accepted")
        val command = EnrolmentCommand(application.applicationId, INSTITUTION, INSTITUTION, INSTITUTION)
        assertThrows(AdmissionException::class.java) { service.enrol(operator, null, "enrol-null-command", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.enrol(operator, EnrolmentCommand(null, INSTITUTION, INSTITUTION, INSTITUTION), "enrol-null-application", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.enrol(operator, EnrolmentCommand(application.applicationId, null, INSTITUTION, INSTITUTION), "enrol-null-institution", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.enrol(operator, EnrolmentCommand(application.applicationId, INSTITUTION, null, INSTITUTION), "enrol-null-operating", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.enrol(operator, EnrolmentCommand(application.applicationId, INSTITUTION, INSTITUTION, null), "enrol-null-awarding", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.enrol(operator, command, "enrol-not-accepted", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.enrol(operator(INSTITUTION, false), command, "enrol-stale", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.enrol(operator(OTHER_INSTITUTION), command, "enrol-cross-tenant", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.enrol(operator, command, "enrol-no-correlation", "reason", null) }
        assertThrows(AdmissionException::class.java) { service.enrol(operator, command, "short", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.enrol(operator, EnrolmentCommand(application.applicationId, OTHER_INSTITUTION, INSTITUTION, INSTITUTION), "enrol-wrong-tenant", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.enrol(operator, EnrolmentCommand(application.applicationId, INSTITUTION, OTHER_INSTITUTION, INSTITUTION), "enrol-wrong-operating", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.enrol(operator, EnrolmentCommand(application.applicationId, INSTITUTION, INSTITUTION, OTHER_INSTITUTION), "enrol-wrong-awarding", "reason", UUID.randomUUID()) }
        assertThrows(AdmissionException::class.java) { service.enrol(null, command, "enrol-no-auth", "reason", UUID.randomUUID()) }
    }

    @Test
    fun validatesStudentEnrolledEventEnvelope() {
        val event = validEnrolledEvent()
        AdmissionService.validateStudentEnrolledEvent(event)
        assertInvalidEnrolledEvent("specversion", "2.0")
        assertInvalidEnrolledEvent("type", "wrong")
        assertInvalidEnrolledEvent("source", "wrong")
        assertInvalidEnrolledEvent("id", "not-uuid")
        assertInvalidEnrolledEvent("time", "not-time")
        assertInvalidEnrolledEvent("aggregateId", "not-uuid")
        assertInvalidEnrolledEvent("institutionId", "not-uuid")
        assertInvalidEnrolledEvent("actorId", "")
        assertInvalidEnrolledEvent("correlationId", "not-uuid")
        assertInvalidEnrolledEvent("causationId", "not-uuid")
        assertInvalidEnrolledEvent("schemaVersion", "v2")
        assertInvalidEnrolledEvent("datacontenttype", "text/plain")
        assertInvalidEnrolledEvent("dataschema", "wrong")
        assertInvalidEnrolledEvent("subject", "student/not-a-uuid")
        assertInvalidEnrolledEvent("subject", 42)
        assertInvalidEnrolledEvent("privacy", "not-map")
        assertInvalidEnrolledEvent("data", "not-map")
        val missingPrivacy = validEnrolledEvent()
        missingPrivacy["privacy"] = mapOf("purpose" to "academic-administration")
        assertThrows(AdmissionException::class.java) { AdmissionService.validateStudentEnrolledEvent(missingPrivacy) }
        val extraData = validEnrolledEvent()
        extraData["data"] = linkedMapOf(
            "studentId" to UUID.randomUUID(),
            "institutionId" to UUID.randomUUID(),
            "applicationId" to UUID.randomUUID(),
            "enrolmentId" to UUID.randomUUID(),
            "linkageId" to UUID.randomUUID(),
            "operatingInstitutionId" to UUID.randomUUID(),
            "awardingInstitutionId" to UUID.randomUUID(),
            "extra" to "field",
        )
        assertThrows(AdmissionException::class.java) { AdmissionService.validateStudentEnrolledEvent(extraData) }
        val invalidValueData = validEnrolledEvent()
        invalidValueData["data"] = linkedMapOf(
            "studentId" to "not-uuid",
            "institutionId" to "not-uuid",
            "applicationId" to "not-uuid",
            "enrolmentId" to "not-uuid",
            "linkageId" to "not-uuid",
            "operatingInstitutionId" to "not-uuid",
            "awardingInstitutionId" to "not-uuid",
        )
        assertThrows(AdmissionException::class.java) { AdmissionService.validateStudentEnrolledEvent(invalidValueData) }
        val extraEnrolledEnvelope = validEnrolledEvent()
        extraEnrolledEnvelope["unexpected"] = "field"
        assertThrows(AdmissionException::class.java) { AdmissionService.validateStudentEnrolledEvent(extraEnrolledEnvelope) }
    }

    companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101")
        private val OTHER_INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000102")
        private val PROGRAMME = UUID.fromString("00000000-0000-0000-0000-000000000201")
        private val POSTGRES = PostgreSQLContainer("postgres:16-alpine")
        private lateinit var dataSource: DataSource
        private lateinit var service: AdmissionService

        @JvmStatic
        @BeforeAll
        fun startDatabase() {
            POSTGRES.start()
            Flyway.configure().dataSource(POSTGRES.jdbcUrl, POSTGRES.username, POSTGRES.password)
                .locations("classpath:db/migration").load().migrate()
            val postgres = PGSimpleDataSource()
            postgres.setURL(POSTGRES.jdbcUrl)
            postgres.user = POSTGRES.username
            postgres.password = POSTGRES.password
            dataSource = postgres
            service = AdmissionService(dataSource, Jackson2ObjectMapperFactory().objectMapper(), "IN")
        }

        @JvmStatic
        @AfterAll
        fun stopDatabase() {
            POSTGRES.stop()
        }

        private fun assertInvalidEvent(key: String, value: Any) {
            val event = validEvent()
            event[key] = value
            assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(event) }
        }

        private fun assertInvalidEnrolledEvent(key: String, value: Any) {
            val event = validEnrolledEvent()
            event[key] = value
            assertThrows(AdmissionException::class.java) { AdmissionService.validateStudentEnrolledEvent(event) }
        }

        private fun submit(operator: Authentication, cycle: AdmissionCycle, applicant: String, key: String): AdmissionApplication =
            submitWithDocuments(operator, cycle, applicant, key, emptyList())

        private fun submitWithDocuments(
            operator: Authentication,
            cycle: AdmissionCycle,
            applicant: String,
            key: String,
            documents: List<UUID?>,
        ): AdmissionApplication = service.submit(
            operator,
            ApplicationCommand(INSTITUTION, cycle.cycleId, PROGRAMME, applicant, documents),
            key,
            "submit",
            UUID.randomUUID(),
            null,
        )

        private fun cycleCommand(institutionId: UUID, name: String): AdmissionCycleCommand {
            val now = Instant.now()
            return AdmissionCycleCommand(institutionId, name, now.minusSeconds(60), now.plusSeconds(3600))
        }

        private fun transition(institutionId: UUID, action: String, items: List<String>?, reason: String?): ApplicationTransitionCommand =
            ApplicationTransitionCommand(institutionId, action, items, reason)

        private fun operator(institutionId: UUID, fresh: Boolean = true): Authentication = Authentication.build(
            "operator-$institutionId",
            listOf("institution-operator"),
            mapOf("iss" to "https://issuer.example", "institution_id" to institutionId.toString(), "authorization_projection_fresh" to fresh.toString()),
        )

        private fun superAdmin(mfa: String): Authentication = Authentication.build(
            "admin",
            listOf("platform-super-admin"),
            linkedMapOf<String, Any>("iss" to "https://issuer.example", "authorization_projection_fresh" to "true", "mfa_assurance" to mfa),
        )

        private fun applicant(reference: String, institutionId: UUID, verified: Boolean = true): Authentication = Authentication.build(
            reference,
            listOf("applicant"),
            mapOf("iss" to "https://issuer.example", "institution_id" to institutionId.toString(), "verified_self_service" to verified.toString()),
        )

        private fun applicantWithClaim(subject: String, reference: String, institutionId: UUID): Authentication = Authentication.build(
            subject,
            listOf("applicant"),
            mapOf("iss" to "https://issuer.example", "institution_id" to institutionId.toString(), "verified_self_service" to "true", "applicant_reference" to reference),
        )

        private fun seedDocument(documentId: UUID, institutionId: UUID, applicantReference: String, scanStatus: String, expiresAt: Instant) {
            dataSource.connection.use { connection ->
                connection.prepareStatement("insert into document_references(document_id, institution_id, applicant_reference, scan_status, expires_at) values (?, ?, ?, ?, ?)").use { statement ->
                    statement.setObject(1, documentId)
                    statement.setObject(2, institutionId)
                    statement.setString(3, applicantReference)
                    statement.setString(4, scanStatus)
                    statement.setTimestamp(5, Timestamp.from(expiresAt))
                    statement.executeUpdate()
                }
            }
        }

        private fun validEvent(): MutableMap<String, Any?> {
            val application = UUID.randomUUID()
            val institution = UUID.randomUUID()
            val privacy = linkedMapOf<String, Any?>(
                "purpose" to "admissions",
                "jurisdiction" to "IN_DPDP",
                "legalBasis" to "requested-service",
                "noticeVersion" to "v1",
                "retentionClass" to "admissions-active",
                "institutionId" to institution,
                "installationRegion" to "IN",
                "dataSubjectRef" to "applicant",
                "processingRestriction" to "NONE",
            )
            val data = linkedMapOf<String, Any?>(
                "applicationId" to application,
                "institutionId" to institution,
                "cycleId" to UUID.randomUUID(),
                "programmeId" to UUID.randomUUID(),
            )
            return linkedMapOf(
                "specversion" to "1.0",
                "id" to UUID.randomUUID(),
                "type" to "student.application.submitted",
                "source" to "admissions-student-service",
                "time" to Instant.now(),
                "subject" to "application/$application",
                "schemaVersion" to "v1",
                "aggregateId" to application,
                "institutionId" to institution,
                "actorId" to "operator",
                "correlationId" to UUID.randomUUID(),
                "causationId" to UUID.randomUUID(),
                "datacontenttype" to "application/json",
                "dataschema" to "https://contracts.placementportal.local/json-schema/v1/application-submitted-event.schema.json",
                "privacy" to privacy,
                "data" to data,
            )
        }

        private fun validEnrolledEvent(): MutableMap<String, Any?> {
            val student = UUID.randomUUID()
            val institution = UUID.randomUUID()
            val privacy = linkedMapOf<String, Any?>(
                "purpose" to "academic-administration",
                "jurisdiction" to "IN_DPDP",
                "legalBasis" to "requested-service",
                "noticeVersion" to "v1",
                "retentionClass" to "academic-statutory",
                "institutionId" to institution,
                "installationRegion" to "IN",
                "dataSubjectRef" to "student:$student",
                "processingRestriction" to "NONE",
            )
            val data = linkedMapOf<String, Any?>(
                "studentId" to student,
                "institutionId" to institution,
                "applicationId" to UUID.randomUUID(),
                "enrolmentId" to UUID.randomUUID(),
                "linkageId" to UUID.randomUUID(),
                "operatingInstitutionId" to institution,
                "awardingInstitutionId" to institution,
            )
            return linkedMapOf(
                "specversion" to "1.0",
                "id" to UUID.randomUUID(),
                "type" to "student.enrolled",
                "source" to "admissions-student-service",
                "time" to Instant.now(),
                "subject" to "student/$student",
                "schemaVersion" to "v1",
                "aggregateId" to student,
                "institutionId" to institution,
                "actorId" to "operator",
                "correlationId" to UUID.randomUUID(),
                "causationId" to UUID.randomUUID(),
                "datacontenttype" to "application/json",
                "dataschema" to "https://contracts.placementportal.local/json-schema/v1/student-enrolled-event.schema.json",
                "privacy" to privacy,
                "data" to data,
            )
        }
    }
}
