package com.subhrodip.placementportal.assessment;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Branch-focused tests for the fail-closed validation helpers. */
final class AssessmentBranchCoverageTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void authorizationRejectsEveryMissingTrustBoundary() {
        Authentication valid = Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", INSTITUTION.toString()));
        AssessmentAuthorization.requireOperator(Authentication.build("platform", List.of("platform-super-admin"),
                Map.of("institution_id", INSTITUTION.toString())), INSTITUTION, "platform review");
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireOperator(valid, null, "reason"));
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireOperator(
                Authentication.build("", List.of("institution-operator"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "reason"));
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireOperator(
                Authentication.build(null, List.of("institution-operator"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "reason"));
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireOperator(
                Authentication.build("operator", List.of("institution-operator"), Map.of()), INSTITUTION, "reason"));
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireOperator(valid, INSTITUTION, null));
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireMfa(null));
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireMfa(
                Authentication.build("operator", List.of(), Map.of("mfa_assurance", "MFA_STALE"))));
        assertThrows(AssessmentException.class, () -> AssessmentAuthorization.requireAuthority(valid, INSTITUTION, null));
    }

    @Test
    void acceptsSupportedRoleClaimsAndRejectsMalformedRealmRoles() {
        String scope = INSTITUTION.toString();
        AssessmentAuthorization.requireOperator(Authentication.build("operator", List.of("ROLE_INSTITUTION_OPERATOR"),
                Map.of("institution_id", scope)), INSTITUTION, "setup");
        AssessmentAuthorization.requireWorkflowRole(Authentication.build("faculty", List.of(),
                Map.of("institution_id", scope, "realm_access", Map.of("roles", List.of("faculty")))),
                INSTITUTION, "review", "REVIEWED");
        AssessmentAuthorization.requireAuthority(Authentication.build("authority", List.of(),
                Map.of("institution_id", scope, "realm_access", Map.of("roles", List.of("ROLE_ASSESSMENT_AUTHORITY")))),
                INSTITUTION, "correct");

        assertEquals(AssessmentError.FORBIDDEN, assertThrows(AssessmentException.class,
                () -> AssessmentAuthorization.requireOperator(Authentication.build("operator", List.of(),
                        Map.of("institution_id", scope, "realm_access", Map.of("roles", "institution-operator"))),
                        INSTITUTION, "setup")).error());
    }

    @Test
    void pureWorkflowAndValidationHelpersCoverAllBranches() throws Exception {
        for (String state : List.of("REVIEWED", "MODERATED", "APPROVED", "UNKNOWN", "")) {
            assertEquals(state.equals("REVIEWED") || state.equals("MODERATED") || state.equals("APPROVED"),
                    invoke("isWorkflowState", state));
        }
        assertEquals(true, invoke("canAdvance", "ENTERED", "REVIEWED"));
        assertEquals(true, invoke("canAdvance", "REVIEWED", "MODERATED"));
        assertEquals(true, invoke("canAdvance", "MODERATED", "APPROVED"));
        assertEquals(false, invoke("canAdvance", "ENTERED", "MODERATED"));
        assertEquals(false, invoke("canAdvance", "REVIEWED", "APPROVED"));
        assertEquals(false, invoke("canAdvance", "MODERATED", "REVIEWED"));

        assertThrows(AssessmentException.class, () -> invoke("requireKey", (Object) null));
        assertThrows(AssessmentException.class, () -> invoke("requireKey", "short"));
        assertThrows(AssessmentException.class, () -> invoke("requireKey", "x".repeat(129)));
        invoke("requireKey", "valid-key");

        assertThrows(AssessmentException.class, () -> invoke("validateScheme", (Object) null));
        assertThrows(AssessmentException.class, () -> invoke("validateScheme",
                new AssessmentSchemeCommand(INSTITUTION, "x".repeat(201), BigDecimal.ONE, BigDecimal.TEN, "r")));
        assertThrows(AssessmentException.class, () -> invoke("validateScheme",
                new AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE, BigDecimal.ZERO, "r")));
        assertThrows(AssessmentException.class, () -> invoke("validateExamination", (Object) null));
        assertThrows(AssessmentException.class, () -> invoke("validateExamination",
                new ExaminationCommand(INSTITUTION, null, UUID.randomUUID(), UUID.randomUUID(), null, "r")));
        assertThrows(AssessmentException.class, () -> invoke("validateMark", (Object) null));
        assertThrows(AssessmentException.class, () -> invoke("validateMark",
                new MarkCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), BigDecimal.valueOf(-1), "r")));

        AssessmentSchemeCommand validScheme = new AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE,
                BigDecimal.TEN, "r");
        assertThrows(AssessmentException.class, () -> invoke("validateScheme",
                new AssessmentSchemeCommand(null, "x", BigDecimal.ONE, BigDecimal.TEN, "r")));
        assertThrows(AssessmentException.class, () -> invoke("validateScheme",
                new AssessmentSchemeCommand(INSTITUTION, null, BigDecimal.ONE, BigDecimal.TEN, "r")));
        assertThrows(AssessmentException.class, () -> invoke("validateScheme",
                new AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE, BigDecimal.ZERO, "r")));
        assertThrows(AssessmentException.class, () -> invoke("validateScheme",
                new AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE.negate(), BigDecimal.TEN, "r")));
        invoke("validateScheme", validScheme);
        invoke("validateScheme", new AssessmentSchemeCommand(INSTITUTION, "weighted", BigDecimal.ONE,
                BigDecimal.TEN, "r", List.of(new ComponentWeight("written", BigDecimal.valueOf(60)),
                new ComponentWeight("viva", BigDecimal.valueOf(40)))));
        assertThrows(AssessmentException.class, () -> invoke("validateScheme", new AssessmentSchemeCommand(
                INSTITUTION, "weighted", BigDecimal.ONE, BigDecimal.TEN, "r",
                List.of(new ComponentWeight("written", BigDecimal.valueOf(60))))));
        assertThrows(AssessmentException.class, () -> invoke("validateScheme", new AssessmentSchemeCommand(
                INSTITUTION, "weighted", BigDecimal.ONE, BigDecimal.TEN, "r",
                List.of(new ComponentWeight("", BigDecimal.valueOf(100))))));

        UUID scheme = UUID.randomUUID();
        UUID course = UUID.randomUUID();
        UUID term = UUID.randomUUID();
        assertThrows(AssessmentException.class, () -> invoke("validateExamination",
                new ExaminationCommand(null, scheme, course, term, Instant.now(), "r")));
        assertThrows(AssessmentException.class, () -> invoke("validateExamination",
                new ExaminationCommand(INSTITUTION, null, course, term, Instant.now(), "r")));
        assertThrows(AssessmentException.class, () -> invoke("validateExamination",
                new ExaminationCommand(INSTITUTION, scheme, null, term, Instant.now(), "r")));
        assertThrows(AssessmentException.class, () -> invoke("validateExamination",
                new ExaminationCommand(INSTITUTION, scheme, course, null, Instant.now(), "r")));
        assertThrows(AssessmentException.class, () -> invoke("validateExamination",
                new ExaminationCommand(INSTITUTION, scheme, course, term, null, "r")));

        UUID examination = UUID.randomUUID();
        UUID student = UUID.randomUUID();
        assertThrows(AssessmentException.class, () -> invoke("validateMark",
                new MarkCommand(null, examination, student, BigDecimal.ONE, "r")));
        assertThrows(AssessmentException.class, () -> invoke("validateMark",
                new MarkCommand(INSTITUTION, null, student, BigDecimal.ONE, "r")));
        assertThrows(AssessmentException.class, () -> invoke("validateMark",
                new MarkCommand(INSTITUTION, examination, null, BigDecimal.ONE, "r")));
        assertThrows(AssessmentException.class, () -> invoke("validateMark",
                new MarkCommand(INSTITUTION, examination, student, null, "r")));
        invoke("validateMark", new MarkCommand(INSTITUTION, examination, student, BigDecimal.ONE, "r"));

        Authentication operator = Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", INSTITUTION.toString()));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).advanceMark(operator, null,
                UUID.randomUUID(), UUID.randomUUID(), "REVIEWED", "valid-key", "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).advanceMark(operator, INSTITUTION,
                null, UUID.randomUUID(), "REVIEWED", "valid-key", "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).advanceMark(operator, INSTITUTION,
                UUID.randomUUID(), null, "REVIEWED", "valid-key", "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).advanceMark(operator, INSTITUTION,
                UUID.randomUUID(), UUID.randomUUID(), null, "valid-key", "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).publish(operator, null,
                UUID.randomUUID(), UUID.randomUUID(), "valid-key", "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).publish(operator, INSTITUTION,
                null, UUID.randomUUID(), "valid-key", "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).publish(operator, INSTITUTION,
                UUID.randomUUID(), null, "valid-key", "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).correctPublished(operator, null,
                UUID.randomUUID(), BigDecimal.ONE, "valid-key", "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).correctPublished(operator, INSTITUTION,
                null, BigDecimal.ONE, "valid-key", "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).correctPublished(operator, INSTITUTION,
                UUID.randomUUID(), null, "valid-key", "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).generateTranscript(operator, null,
                UUID.randomUUID(), "valid-key", "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).generateTranscript(operator, INSTITUTION,
                null, "valid-key", "reason"));
        AssessmentService contextService = new AssessmentService(null);
        String correlationId = "00000000-0000-0000-0000-000000000030";
        String traceparent = "00-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbb-01";
        assertThrows(AssessmentException.class, () -> contextService.publish(operator, INSTITUTION,
                UUID.randomUUID(), UUID.randomUUID(), "valid-key", "reason", correlationId, null));
        assertThrows(AssessmentException.class, () -> contextService.publish(operator, INSTITUTION,
                UUID.randomUUID(), UUID.randomUUID(), "valid-key", "reason", null, traceparent));
        assertThrows(AssessmentException.class, () -> contextService.publish(operator, INSTITUTION,
                UUID.randomUUID(), UUID.randomUUID(), "valid-key", "reason", correlationId, "not-a-trace"));
        assertThrows(AssessmentException.class, () -> contextService.publish(operator, INSTITUTION,
                UUID.randomUUID(), UUID.randomUUID(), "valid-key", "reason", "not-a-uuid", traceparent));
        assertThrows(AssessmentException.class, () -> contextService.correctPublished(operator, INSTITUTION,
                UUID.randomUUID(), BigDecimal.ONE, "valid-key", "reason", correlationId, null));
        assertThrows(AssessmentException.class, () -> contextService.generateTranscript(operator, INSTITUTION,
                UUID.randomUUID(), "valid-key", "reason", correlationId, "not-a-trace"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).getTranscript(operator, null,
                UUID.randomUUID(), "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).getTranscript(operator, INSTITUTION,
                null, "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).getResult(operator, null,
                UUID.randomUUID(), "reason"));
        assertThrows(AssessmentException.class, () -> new AssessmentService(null).getResult(operator, INSTITUTION,
                null, "reason"));
    }

    @Test
    void gradeBoundariesAndPointMappingAreExplicit() {
        assertEquals("F", AssessmentService.grade(BigDecimal.valueOf(40), BigDecimal.valueOf(50), BigDecimal.valueOf(100)));
        assertEquals("E", AssessmentService.grade(BigDecimal.valueOf(59.99), BigDecimal.valueOf(40), BigDecimal.valueOf(100)));
        assertEquals("D", AssessmentService.grade(BigDecimal.valueOf(60), BigDecimal.valueOf(40), BigDecimal.valueOf(100)));
        assertEquals("C", AssessmentService.grade(BigDecimal.valueOf(70), BigDecimal.valueOf(40), BigDecimal.valueOf(100)));
        assertEquals("B", AssessmentService.grade(BigDecimal.valueOf(80), BigDecimal.valueOf(40), BigDecimal.valueOf(100)));
        assertEquals("A", AssessmentService.grade(BigDecimal.valueOf(90), BigDecimal.valueOf(40), BigDecimal.valueOf(100)));
        for (String grade : List.of("A", "B", "C", "D", "E", "F")) {
            AssessmentService.gradePoint(grade);
        }
    }

    @Test
    void weightedValidationHelpersRejectMalformedComponentMarks() throws Exception {
        invoke("normalizedComponents", new AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE,
                BigDecimal.TEN, "r", null));
        for (ComponentWeight component : Arrays.asList(
                null,
                new ComponentWeight(null, BigDecimal.ONE),
                new ComponentWeight("x".repeat(101), BigDecimal.ONE),
                new ComponentWeight("x", null),
                new ComponentWeight("x", BigDecimal.ZERO))) {
            AssessmentSchemeCommand command = new AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE,
                    BigDecimal.TEN, "r", Arrays.asList(component));
            assertThrows(AssessmentException.class, () -> invoke("normalizedComponents", command));
        }
        assertEquals(BigDecimal.valueOf(8), invoke("checkedMark", BigDecimal.valueOf(8), BigDecimal.TEN));
        for (BigDecimal invalid : Arrays.asList(null, BigDecimal.valueOf(-1), BigDecimal.valueOf(11))) {
            assertThrows(AssessmentException.class, () -> invoke("checkedMark", invalid, BigDecimal.TEN));
        }
    }

    private static Object invoke(String name, Object... args) throws Exception {
        Class<?>[] signature = switch (name) {
            case "canAdvance" -> new Class<?>[]{String.class, String.class};
            case "checkedMark" -> new Class<?>[]{BigDecimal.class, BigDecimal.class};
            case "isWorkflowState", "requireKey", "validateScheme", "validateExamination", "validateMark", "normalizedComponents" ->
                    new Class<?>[]{name.equals("isWorkflowState") || name.equals("requireKey") ? String.class : Object.class};
            default -> throw new IllegalArgumentException(name);
        };
        Method method;
        if (name.equals("validateScheme")) method = AssessmentService.class.getDeclaredMethod(name, AssessmentSchemeCommand.class);
        else if (name.equals("validateExamination")) method = AssessmentService.class.getDeclaredMethod(name, ExaminationCommand.class);
        else if (name.equals("validateMark")) method = AssessmentService.class.getDeclaredMethod(name, MarkCommand.class);
        else if (name.equals("normalizedComponents")) method = AssessmentService.class.getDeclaredMethod(name, AssessmentSchemeCommand.class);
        else method = AssessmentService.class.getDeclaredMethod(name, signature);
        method.setAccessible(true);
        try {
            return method.invoke(null, args);
        } catch (InvocationTargetException exception) {
            if (exception.getCause() instanceof RuntimeException runtime) throw runtime;
            throw exception;
        }
    }
}
