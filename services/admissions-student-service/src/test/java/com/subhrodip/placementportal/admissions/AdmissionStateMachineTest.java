package com.subhrodip.placementportal.admissions;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.util.UUID;
import java.util.LinkedHashMap;
import java.util.Map;

class AdmissionStateMachineTest {
    @Test
    void acceptsOnlyAnOfferedApplication() {
        assertEquals("ACCEPTED", invoke("OFFERED", "ACCEPT"));
        assertThrows(AdmissionException.class, () -> invoke("SUBMITTED", "ACCEPT"));
    }

    @Test
    void informationRequestRequiresAReviewState() {
        assertEquals("NEEDS_INFORMATION", invoke("UNDER_REVIEW", "REQUEST_INFORMATION"));
        assertThrows(AdmissionException.class, () -> invoke("OFFERED", "REQUEST_INFORMATION"));
    }

    @Test
    void verificationDecisionIsExplicitAndRequiresReview() {
        assertEquals("UNDER_REVIEW", invoke("UNDER_REVIEW", "VERIFY"));
        assertThrows(AdmissionException.class, () -> invoke("SUBMITTED", "VERIFY"));
    }

    @Test
    void submittedEventRejectsAnUntrustedShape() {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("specversion", "1.0");
        event.put("type", "student.application.submitted");
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(event));
    }

    @Test
    void submittedEventRejectsMismatchedAggregateAndTypedData() {
        UUID applicationId = UUID.randomUUID();
        UUID institutionId = UUID.randomUUID();
        Map<String, Object> event = validSubmittedEvent(applicationId, institutionId);
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) event.get("data");
        data.put("institutionId", UUID.randomUUID());

        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(event));

        data.put("institutionId", institutionId);
        event.put("subject", "application/" + UUID.randomUUID());
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(event));
    }

    @Test
    void submittedEventAcceptsTypedPrivacyEnvelope() {
        UUID applicationId = UUID.randomUUID();
        UUID institutionId = UUID.randomUUID();
        Map<String, Object> event = validSubmittedEvent(applicationId, institutionId);

        AdmissionService.validateApplicationSubmittedEvent(event);

        @SuppressWarnings("unchecked")
        Map<String, Object> privacy = (Map<String, Object>) event.get("privacy");
        privacy.put("institutionId", UUID.randomUUID());
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(event));

        privacy.put("institutionId", institutionId);
        privacy.put("unexpected", "value");
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(event));

        privacy.remove("unexpected");
        event.put("traceparent", "invalid");
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(event));

        event.remove("traceparent");
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) event.get("data");
        data.put("cycleId", "not-a-uuid");
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(event));
    }

    @Test
    void submittedEventCoversPrivacyEnumsAndOptionalTrace() {
        Map<String, Object> traced = validSubmittedEvent(UUID.randomUUID(), UUID.randomUUID());
        traced.put("traceparent", "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01");
        AdmissionService.validateApplicationSubmittedEvent(traced);

        assertInvalidPrivacy("jurisdiction", "UNKNOWN");
        assertInvalidPrivacy("installationRegion", "UNKNOWN");
        assertInvalidPrivacy("processingRestriction", "UNKNOWN");

        Map<String, Object> nonString = validSubmittedEvent(UUID.randomUUID(), UUID.randomUUID());
        @SuppressWarnings("unchecked")
        Map<String, Object> privacy = (Map<String, Object>) nonString.get("privacy");
        privacy.put("purpose", 42);
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(nonString));
    }

    private static void assertInvalidPrivacy(String key, Object value) {
        Map<String, Object> event = validSubmittedEvent(UUID.randomUUID(), UUID.randomUUID());
        @SuppressWarnings("unchecked")
        Map<String, Object> privacy = (Map<String, Object>) event.get("privacy");
        privacy.put(key, value);
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(event));
    }

    private static Map<String, Object> validSubmittedEvent(UUID applicationId, UUID institutionId) {
        UUID cycleId = UUID.randomUUID();
        UUID programmeId = UUID.randomUUID();
        Map<String, Object> privacy = new LinkedHashMap<>();
        privacy.put("purpose", "admissions");
        privacy.put("jurisdiction", "IN_DPDP");
        privacy.put("legalBasis", "requested-service");
        privacy.put("noticeVersion", "v1");
        privacy.put("retentionClass", "admissions-active");
        privacy.put("institutionId", institutionId);
        privacy.put("installationRegion", "IN");
        privacy.put("dataSubjectRef", "applicant:synthetic");
        privacy.put("processingRestriction", "NONE");
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("specversion", "1.0");
        event.put("id", UUID.randomUUID());
        event.put("type", "student.application.submitted");
        event.put("source", "admissions-student-service");
        event.put("time", Instant.now());
        event.put("subject", "application/" + applicationId);
        event.put("schemaVersion", "v1");
        event.put("aggregateId", applicationId);
        event.put("institutionId", institutionId);
        event.put("actorId", "operator");
        event.put("correlationId", UUID.randomUUID());
        event.put("causationId", UUID.randomUUID());
        event.put("datacontenttype", "application/json");
        event.put("dataschema", "https://contracts.placementportal.local/json-schema/v1/application-submitted-event.schema.json");
        event.put("privacy", privacy);
        event.put("data", new LinkedHashMap<>(Map.of("applicationId", applicationId,
                "institutionId", institutionId, "cycleId", cycleId, "programmeId", programmeId)));
        return event;
    }

    private static String invoke(String state, String action) {
        return AdmissionService.nextState(state, action);
    }
}
