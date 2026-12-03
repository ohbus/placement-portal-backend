package com.subhrodip.placementportal.assessment;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AssessmentRulesTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void gradesPassAndThresholds() {
        assertEquals("F", AssessmentService.grade(BigDecimal.valueOf(39), BigDecimal.valueOf(40), BigDecimal.valueOf(100)));
        assertEquals("E", AssessmentService.grade(BigDecimal.valueOf(59), BigDecimal.valueOf(40), BigDecimal.valueOf(100)));
        assertEquals("D", AssessmentService.grade(BigDecimal.valueOf(60), BigDecimal.valueOf(40), BigDecimal.valueOf(100)));
        assertEquals("C", AssessmentService.grade(BigDecimal.valueOf(70), BigDecimal.valueOf(40), BigDecimal.valueOf(100)));
        assertEquals("B", AssessmentService.grade(BigDecimal.valueOf(80), BigDecimal.valueOf(40), BigDecimal.valueOf(100)));
        assertEquals("A", AssessmentService.grade(BigDecimal.valueOf(90), BigDecimal.valueOf(40), BigDecimal.valueOf(100)));
    }

    @Test
    void gradeRejectsInvalidBoundsAndUnknownPoint() {
        assertThrows(AssessmentException.class, () -> AssessmentService.grade(null, BigDecimal.ONE, BigDecimal.TEN));
        assertThrows(AssessmentException.class, () -> AssessmentService.grade(BigDecimal.valueOf(-1), BigDecimal.ONE, BigDecimal.TEN));
        assertThrows(AssessmentException.class, () -> AssessmentService.grade(BigDecimal.valueOf(11), BigDecimal.ONE, BigDecimal.TEN));
        assertThrows(AssessmentException.class, () -> AssessmentService.grade(BigDecimal.ONE, BigDecimal.valueOf(11), BigDecimal.TEN));
        assertThrows(AssessmentException.class, () -> AssessmentService.grade(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ZERO));
        assertThrows(AssessmentException.class, () -> AssessmentService.grade(BigDecimal.ONE, BigDecimal.ONE, null));
        assertEquals(BigDecimal.TEN, AssessmentService.gradePoint("A"));
        assertEquals(BigDecimal.ZERO, AssessmentService.gradePoint("F"));
        assertThrows(AssessmentException.class, () -> AssessmentService.gradePoint(null));
        assertThrows(AssessmentException.class, () -> AssessmentService.gradePoint("X"));
    }

    @Test
    void duplicateComponentNamesAreRejectedBeforePersistence() {
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).createScheme(
                Authentication.build("operator", List.of("institution-operator"),
                        Map.of("institution_id", INSTITUTION.toString())),
                new AssessmentSchemeCommand(INSTITUTION, "duplicate", BigDecimal.ONE, BigDecimal.TEN, "setup",
                        List.of(new ComponentWeight("written", BigDecimal.valueOf(50)),
                                new ComponentWeight(" written ", BigDecimal.valueOf(50)))),
                "duplicate-component-key"));
    }

    @Test
    void operatorRequiresRoleInstitutionAndReason() {
        Authentication operator = Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", INSTITUTION.toString()));
        AssessmentAuthorization.requireOperator(operator, INSTITUTION, "mark review");
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireOperator(null, INSTITUTION, "reason"));
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireOperator(
                Authentication.build("student", List.of("student"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "reason"));
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireOperator(operator,
                UUID.randomUUID(), "reason"));
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireOperator(operator, INSTITUTION, " "));
    }

    @Test
    void authorityAndMfaFailClosed() {
        Authentication authority = Authentication.build("authority", List.of("assessment-authority"),
                Map.of("institution_id", INSTITUTION.toString(), "mfa_assurance", "MFA_RECENT"));
        AssessmentAuthorization.requireAuthority(authority, INSTITUTION, "approved correction");
        AssessmentAuthorization.requireMfa(authority);
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireAuthority(
                authority, INSTITUTION, " "));
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireAuthority(
                Authentication.build("operator", List.of("institution-operator"),
                        Map.of("institution_id", INSTITUTION.toString())), INSTITUTION, "correction"));
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireMfa(
                Authentication.build("authority", List.of("assessment-authority"),
                        Map.of("institution_id", INSTITUTION.toString()))));
        AssessmentException exception = new AssessmentException(AssessmentError.NOT_FOUND);
        assertEquals(AssessmentError.NOT_FOUND, exception.error());
        assertEquals("NOT_FOUND", exception.getMessage());
    }

    @Test
    void workflowStagesRequireTheirDistinctAuthorities() {
        AssessmentAuthorization.requireWorkflowRole(Authentication.build("faculty", List.of("faculty"),
                Map.of("institution_id", INSTITUTION.toString())), INSTITUTION, "review", "REVIEWED");
        AssessmentAuthorization.requireWorkflowRole(Authentication.build("moderator", List.of("assessment-moderator"),
                Map.of("institution_id", INSTITUTION.toString())), INSTITUTION, "moderate", "MODERATED");
        AssessmentAuthorization.requireWorkflowRole(Authentication.build("authority", List.of("assessment-authority"),
                Map.of("institution_id", INSTITUTION.toString())), INSTITUTION, "approve", "APPROVED");
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireWorkflowRole(
                Authentication.build("faculty", List.of("faculty"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "moderate", "MODERATED"));
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireWorkflowRole(
                Authentication.build("operator", List.of("institution-operator"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "unknown", "UNKNOWN"));
    }
}
