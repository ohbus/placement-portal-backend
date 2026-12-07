package com.subhrodip.placementportal.admissions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class AdmissionStateMachineTest {
    @Test
    fun acceptsOnlyAnOfferedApplication() {
        assertEquals("ACCEPTED", invoke("OFFERED", "ACCEPT"))
        assertThrows(AdmissionException::class.java) { invoke("SUBMITTED", "ACCEPT") }
    }

    @Test
    fun informationRequestRequiresAReviewState() {
        assertEquals("NEEDS_INFORMATION", invoke("UNDER_REVIEW", "REQUEST_INFORMATION"))
        assertThrows(AdmissionException::class.java) { invoke("OFFERED", "REQUEST_INFORMATION") }
    }

    @Test
    fun verificationDecisionIsExplicitAndRequiresReview() {
        assertEquals("UNDER_REVIEW", invoke("UNDER_REVIEW", "VERIFY"))
        assertThrows(AdmissionException::class.java) { invoke("SUBMITTED", "VERIFY") }
    }

    @Test
    fun submittedEventRejectsAnUntrustedShape() {
        val event = linkedMapOf<String, Any?>(
            "specversion" to "1.0",
            "type" to "student.application.submitted",
        )
        assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(event) }
    }

    @Test
    fun submittedEventRejectsMismatchedAggregateAndTypedData() {
        val applicationId = UUID.randomUUID()
        val institutionId = UUID.randomUUID()
        val event = validSubmittedEvent(applicationId, institutionId)
        @Suppress("UNCHECKED_CAST")
        val data = event["data"] as MutableMap<String, Any?>
        data["institutionId"] = UUID.randomUUID()

        assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(event) }

        data["institutionId"] = institutionId
        event["subject"] = "application/${UUID.randomUUID()}"
        assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(event) }
    }

    @Test
    fun submittedEventAcceptsTypedPrivacyEnvelope() {
        val applicationId = UUID.randomUUID()
        val institutionId = UUID.randomUUID()
        val event = validSubmittedEvent(applicationId, institutionId)

        AdmissionService.validateApplicationSubmittedEvent(event)

        @Suppress("UNCHECKED_CAST")
        val privacy = event["privacy"] as MutableMap<String, Any?>
        privacy["institutionId"] = UUID.randomUUID()
        assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(event) }

        privacy["institutionId"] = institutionId
        privacy["unexpected"] = "value"
        assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(event) }

        privacy.remove("unexpected")
        event["traceparent"] = "invalid"
        assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(event) }

        event.remove("traceparent")
        @Suppress("UNCHECKED_CAST")
        val data = event["data"] as MutableMap<String, Any?>
        data["cycleId"] = "not-a-uuid"
        assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(event) }
    }

    @Test
    fun submittedEventCoversPrivacyEnumsAndOptionalTrace() {
        val traced = validSubmittedEvent(UUID.randomUUID(), UUID.randomUUID())
        traced["traceparent"] = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01"
        AdmissionService.validateApplicationSubmittedEvent(traced)

        assertInvalidPrivacy("jurisdiction", "UNKNOWN")
        assertInvalidPrivacy("installationRegion", "UNKNOWN")
        assertInvalidPrivacy("processingRestriction", "UNKNOWN")

        val nonString = validSubmittedEvent(UUID.randomUUID(), UUID.randomUUID())
        @Suppress("UNCHECKED_CAST")
        val privacy = nonString["privacy"] as MutableMap<String, Any?>
        privacy["purpose"] = 42
        assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(nonString) }
    }

    companion object {
        private fun assertInvalidPrivacy(key: String, value: Any) {
            val event = validSubmittedEvent(UUID.randomUUID(), UUID.randomUUID())
            @Suppress("UNCHECKED_CAST")
            val privacy = event["privacy"] as MutableMap<String, Any?>
            privacy[key] = value
            assertThrows(AdmissionException::class.java) { AdmissionService.validateApplicationSubmittedEvent(event) }
        }

        private fun validSubmittedEvent(applicationId: UUID, institutionId: UUID): MutableMap<String, Any?> {
            val cycleId = UUID.randomUUID()
            val programmeId = UUID.randomUUID()
            val privacy = linkedMapOf<String, Any?>(
                "purpose" to "admissions",
                "jurisdiction" to "IN_DPDP",
                "legalBasis" to "requested-service",
                "noticeVersion" to "v1",
                "retentionClass" to "admissions-active",
                "institutionId" to institutionId,
                "installationRegion" to "IN",
                "dataSubjectRef" to "applicant:synthetic",
                "processingRestriction" to "NONE",
            )
            return linkedMapOf(
                "specversion" to "1.0",
                "id" to UUID.randomUUID(),
                "type" to "student.application.submitted",
                "source" to "admissions-student-service",
                "time" to Instant.now(),
                "subject" to "application/$applicationId",
                "schemaVersion" to "v1",
                "aggregateId" to applicationId,
                "institutionId" to institutionId,
                "actorId" to "operator",
                "correlationId" to UUID.randomUUID(),
                "causationId" to UUID.randomUUID(),
                "datacontenttype" to "application/json",
                "dataschema" to "https://contracts.placementportal.local/json-schema/v1/application-submitted-event.schema.json",
                "privacy" to privacy,
                "data" to linkedMapOf(
                    "applicationId" to applicationId,
                    "institutionId" to institutionId,
                    "cycleId" to cycleId,
                    "programmeId" to programmeId,
                ),
            )
        }

        private fun invoke(state: String, action: String): String = AdmissionService.nextState(state, action)
    }
}
