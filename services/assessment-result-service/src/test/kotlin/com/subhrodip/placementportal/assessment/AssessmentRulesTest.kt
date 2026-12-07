package com.subhrodip.placementportal.assessment

import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.assertThrows
import java.math.BigDecimal
import java.util.UUID

class AssessmentRulesTest {
    private val institution = UUID.fromString("00000000-0000-0000-0000-000000000001")

    @Test
    fun gradesPassAndThresholds() {
        assertEquals("F", AssessmentService.grade(BigDecimal.valueOf(39), BigDecimal.valueOf(40), BigDecimal.valueOf(100)))
        assertEquals("E", AssessmentService.grade(BigDecimal.valueOf(59), BigDecimal.valueOf(40), BigDecimal.valueOf(100)))
        assertEquals("D", AssessmentService.grade(BigDecimal.valueOf(60), BigDecimal.valueOf(40), BigDecimal.valueOf(100)))
        assertEquals("C", AssessmentService.grade(BigDecimal.valueOf(70), BigDecimal.valueOf(40), BigDecimal.valueOf(100)))
        assertEquals("B", AssessmentService.grade(BigDecimal.valueOf(80), BigDecimal.valueOf(40), BigDecimal.valueOf(100)))
        assertEquals("A", AssessmentService.grade(BigDecimal.valueOf(90), BigDecimal.valueOf(40), BigDecimal.valueOf(100)))
    }

    @Test
    fun gradeRejectsInvalidBoundsAndUnknownPoint() {
        assertThrows<AssessmentException> { AssessmentService.grade(null, BigDecimal.ONE, BigDecimal.TEN) }
        assertThrows<AssessmentException> { AssessmentService.grade(BigDecimal.valueOf(-1), BigDecimal.ONE, BigDecimal.TEN) }
        assertThrows<AssessmentException> { AssessmentService.grade(BigDecimal.valueOf(11), BigDecimal.ONE, BigDecimal.TEN) }
        assertThrows<AssessmentException> { AssessmentService.grade(BigDecimal.ONE, BigDecimal.valueOf(11), BigDecimal.TEN) }
        assertThrows<AssessmentException> { AssessmentService.grade(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ZERO) }
        assertThrows<AssessmentException> { AssessmentService.grade(BigDecimal.ONE, BigDecimal.ONE, null) }
        assertEquals(BigDecimal.TEN, AssessmentService.gradePoint("A"))
        assertEquals(BigDecimal.ZERO, AssessmentService.gradePoint("F"))
        assertThrows<AssessmentException> { AssessmentService.gradePoint(null) }
        assertThrows<AssessmentException> { AssessmentService.gradePoint("X") }
    }

    @Test
    fun duplicateComponentNamesAreRejectedBeforePersistence() {
        assertThrows<AssessmentException> {
            AssessmentService(null).createScheme(
                Authentication.build("operator", listOf("institution-operator"), mapOf("institution_id" to institution.toString())),
                AssessmentSchemeCommand(institution, "duplicate", BigDecimal.ONE, BigDecimal.TEN, "setup",
                    listOf(ComponentWeight("written", BigDecimal.valueOf(50)), ComponentWeight(" written ", BigDecimal.valueOf(50)))),
                "duplicate-component-key",
            )
        }
    }

    @Test
    fun operatorRequiresRoleInstitutionAndReason() {
        val operator = Authentication.build("operator", listOf("institution-operator"), mapOf("institution_id" to institution.toString()))
        AssessmentAuthorization.requireOperator(operator, institution, "mark review")
        assertThrows<AssessmentException> { AssessmentAuthorization.requireOperator(null, institution, "reason") }
        assertThrows<AssessmentException> {
            AssessmentAuthorization.requireOperator(Authentication.build("student", listOf("student"), mapOf("institution_id" to institution.toString())), institution, "reason")
        }
        assertThrows<AssessmentException> { AssessmentAuthorization.requireOperator(operator, UUID.randomUUID(), "reason") }
        assertThrows<AssessmentException> { AssessmentAuthorization.requireOperator(operator, institution, " ") }
    }

    @Test
    fun authorityAndMfaFailClosed() {
        val authority = Authentication.build("authority", listOf("assessment-authority"), mapOf("institution_id" to institution.toString(), "mfa_assurance" to "MFA_RECENT"))
        AssessmentAuthorization.requireAuthority(authority, institution, "approved correction")
        AssessmentAuthorization.requireMfa(authority)
        assertThrows<AssessmentException> { AssessmentAuthorization.requireAuthority(authority, institution, " ") }
        assertThrows<AssessmentException> {
            AssessmentAuthorization.requireAuthority(Authentication.build("operator", listOf("institution-operator"), mapOf("institution_id" to institution.toString())), institution, "correction")
        }
        assertThrows<AssessmentException> {
            AssessmentAuthorization.requireMfa(Authentication.build("authority", listOf("assessment-authority"), mapOf("institution_id" to institution.toString())))
        }
        val exception = AssessmentException(AssessmentError.NOT_FOUND)
        assertEquals(AssessmentError.NOT_FOUND, exception.error)
        assertEquals("NOT_FOUND", exception.message)
        assertEquals(HttpStatus.BAD_REQUEST, AssessmentException(AssessmentError.INVALID_REQUEST).status)
        assertEquals(HttpStatus.BAD_REQUEST, AssessmentException(AssessmentError.CORRECTION_REQUIRES_REASON).status)
        assertEquals(HttpStatus.FORBIDDEN, AssessmentException(AssessmentError.FORBIDDEN).status)
        assertEquals(HttpStatus.NOT_FOUND, AssessmentException(AssessmentError.NOT_FOUND).status)
        assertEquals(HttpStatus.NOT_FOUND, AssessmentException(AssessmentError.TRANSCRIPT_UNAVAILABLE).status)
        assertEquals(HttpStatus.CONFLICT, AssessmentException(AssessmentError.IDEMPOTENCY_CONFLICT).status)
        assertEquals(HttpStatus.CONFLICT, AssessmentException(AssessmentError.PUBLICATION_BLOCKED).status)
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, AssessmentException(AssessmentError.DATABASE_UNAVAILABLE).status)
    }

    @Test
    fun workflowStagesRequireDistinctAuthorities() {
        AssessmentAuthorization.requireWorkflowRole(Authentication.build("faculty", listOf("faculty"), mapOf("institution_id" to institution.toString())), institution, "review", "REVIEWED")
        AssessmentAuthorization.requireWorkflowRole(Authentication.build("moderator", listOf("assessment-moderator"), mapOf("institution_id" to institution.toString())), institution, "moderate", "MODERATED")
        AssessmentAuthorization.requireWorkflowRole(Authentication.build("authority", listOf("assessment-authority"), mapOf("institution_id" to institution.toString())), institution, "approve", "APPROVED")
        assertThrows<AssessmentException> {
            AssessmentAuthorization.requireWorkflowRole(Authentication.build("faculty", listOf("faculty"), mapOf("institution_id" to institution.toString())), institution, "moderate", "MODERATED")
        }
        assertThrows<AssessmentException> {
            AssessmentAuthorization.requireWorkflowRole(Authentication.build("operator", listOf("institution-operator"), mapOf("institution_id" to institution.toString())), institution, "unknown", "UNKNOWN")
        }
    }
}
