package com.subhrodip.placementportal.admissions;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
    void submittedEventRejectsAnUntrustedShape() {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("specversion", "1.0");
        event.put("type", "student.application.submitted");
        assertThrows(AdmissionException.class, () -> AdmissionService.validateApplicationSubmittedEvent(event));
    }

    private static String invoke(String state, String action) {
        return AdmissionService.nextState(state, action);
    }
}
