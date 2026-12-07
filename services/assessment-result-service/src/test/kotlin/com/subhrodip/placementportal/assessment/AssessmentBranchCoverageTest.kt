package com.subhrodip.placementportal.assessment

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.lang.reflect.InvocationTargetException
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/** Branch-focused tests for the fail-closed validation helpers. */
class AssessmentBranchCoverageTest {
    @Test
    fun authorizationRejectsEveryMissingTrustBoundary() {
        val valid = Authentication.build(
            "operator",
            listOf("institution-operator"),
            mapOf("institution_id" to INSTITUTION.toString())
        )
        AssessmentAuthorization.requireOperator(
            Authentication.build(
                "platform",
                listOf("platform-super-admin"),
                mapOf("institution_id" to INSTITUTION.toString())
            ),
            INSTITUTION,
            "platform review"
        )
        assertThrows<AssessmentException> { AssessmentAuthorization.requireOperator(valid, null, "reason") }
        assertThrows<AssessmentException> {
            AssessmentAuthorization.requireOperator(
                Authentication.build("", listOf("institution-operator"), mapOf("institution_id" to INSTITUTION.toString())),
                INSTITUTION,
                "reason"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentAuthorization.requireOperator(
                object : Authentication {
                    override fun getName(): String? = null
                    override fun getAttributes(): Map<String, Any> = mapOf("institution_id" to INSTITUTION.toString())
                    override fun getRoles(): Collection<String> = listOf("institution-operator")
                },
                INSTITUTION,
                "reason"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentAuthorization.requireOperator(
                Authentication.build("operator", listOf("institution-operator"), emptyMap()),
                INSTITUTION,
                "reason"
            )
        }
        assertThrows<AssessmentException> { AssessmentAuthorization.requireOperator(valid, INSTITUTION, null) }
        assertThrows<AssessmentException> { AssessmentAuthorization.requireMfa(null) }
        assertThrows<AssessmentException> {
            AssessmentAuthorization.requireMfa(
                Authentication.build("operator", emptyList(), mapOf("mfa_assurance" to "MFA_STALE"))
            )
        }
        assertThrows<AssessmentException> { AssessmentAuthorization.requireAuthority(valid, INSTITUTION, null) }
    }

    @Test
    fun acceptsSupportedRoleClaimsAndRejectsMalformedRealmRoles() {
        val scope = INSTITUTION.toString()
        AssessmentAuthorization.requireOperator(
            Authentication.build("operator", listOf("ROLE_INSTITUTION_OPERATOR"), mapOf("institution_id" to scope)),
            INSTITUTION,
            "setup"
        )
        AssessmentAuthorization.requireWorkflowRole(
            Authentication.build(
                "faculty",
                emptyList(),
                mapOf("institution_id" to scope, "realm_access" to mapOf("roles" to listOf("faculty")))
            ),
            INSTITUTION,
            "review",
            "REVIEWED"
        )
        AssessmentAuthorization.requireAuthority(
            Authentication.build(
                "authority",
                emptyList(),
                mapOf("institution_id" to scope, "realm_access" to mapOf("roles" to listOf("ROLE_ASSESSMENT_AUTHORITY")))
            ),
            INSTITUTION,
            "correct"
        )

        val exception = assertThrows<AssessmentException> {
            AssessmentAuthorization.requireOperator(
                Authentication.build(
                    "operator",
                    emptyList(),
                    mapOf("institution_id" to scope, "realm_access" to mapOf("roles" to "institution-operator"))
                ),
                INSTITUTION,
                "setup"
            )
        }
        assertEquals(AssessmentError.FORBIDDEN, exception.error)
    }

    @Test
    fun pureWorkflowAndValidationHelpersCoverAllBranches() {
        for (state in listOf("REVIEWED", "MODERATED", "APPROVED", "UNKNOWN", "")) {
            assertEquals(
                state == "REVIEWED" || state == "MODERATED" || state == "APPROVED",
                invoke("isWorkflowState", state)
            )
        }
        assertEquals(true, invoke("canAdvance", "ENTERED", "REVIEWED"))
        assertEquals(true, invoke("canAdvance", "REVIEWED", "MODERATED"))
        assertEquals(true, invoke("canAdvance", "MODERATED", "APPROVED"))
        assertEquals(false, invoke("canAdvance", "ENTERED", "MODERATED"))
        assertEquals(false, invoke("canAdvance", "REVIEWED", "APPROVED"))
        assertEquals(false, invoke("canAdvance", "MODERATED", "REVIEWED"))

        assertThrows<AssessmentException> { invoke("requireKey", null) }
        assertThrows<AssessmentException> { invoke("requireKey", "short") }
        assertThrows<AssessmentException> { invoke("requireKey", "x".repeat(129)) }
        invoke("requireKey", "valid-key")

        assertThrows<AssessmentException> { invoke("validateScheme", null) }
        assertThrows<AssessmentException> {
            invoke(
                "validateScheme",
                AssessmentSchemeCommand(INSTITUTION, "x".repeat(201), BigDecimal.ONE, BigDecimal.TEN, "r")
            )
        }
        assertThrows<AssessmentException> {
            invoke(
                "validateScheme",
                AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE, BigDecimal.ZERO, "r")
            )
        }
        assertThrows<AssessmentException> { invoke("validateExamination", null) }
        assertThrows<AssessmentException> {
            invoke(
                "validateExamination",
                ExaminationCommand(INSTITUTION, null, UUID.randomUUID(), UUID.randomUUID(), null, "r")
            )
        }
        assertThrows<AssessmentException> { invoke("validateMark", null) }
        assertThrows<AssessmentException> {
            invoke(
                "validateMark",
                MarkCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), BigDecimal.valueOf(-1), "r")
            )
        }

        val validScheme = AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE, BigDecimal.TEN, "r")
        assertThrows<AssessmentException> {
            invoke("validateScheme", AssessmentSchemeCommand(null, "x", BigDecimal.ONE, BigDecimal.TEN, "r"))
        }
        assertThrows<AssessmentException> {
            invoke("validateScheme", AssessmentSchemeCommand(INSTITUTION, null, BigDecimal.ONE, BigDecimal.TEN, "r"))
        }
        assertThrows<AssessmentException> {
            invoke("validateScheme", AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE, BigDecimal.ZERO, "r"))
        }
        assertThrows<AssessmentException> {
            invoke(
                "validateScheme",
                AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE.negate(), BigDecimal.TEN, "r")
            )
        }
        invoke("validateScheme", validScheme)
        invoke(
            "validateScheme",
            AssessmentSchemeCommand(
                INSTITUTION,
                "weighted",
                BigDecimal.ONE,
                BigDecimal.TEN,
                "r",
                listOf(
                    ComponentWeight("written", BigDecimal.valueOf(60)),
                    ComponentWeight("viva", BigDecimal.valueOf(40))
                )
            )
        )
        assertThrows<AssessmentException> {
            invoke(
                "validateScheme",
                AssessmentSchemeCommand(
                    INSTITUTION,
                    "weighted",
                    BigDecimal.ONE,
                    BigDecimal.TEN,
                    "r",
                    listOf(ComponentWeight("written", BigDecimal.valueOf(60)))
                )
            )
        }
        assertThrows<AssessmentException> {
            invoke(
                "validateScheme",
                AssessmentSchemeCommand(
                    INSTITUTION,
                    "weighted",
                    BigDecimal.ONE,
                    BigDecimal.TEN,
                    "r",
                    listOf(ComponentWeight("", BigDecimal.valueOf(100)))
                )
            )
        }

        val scheme = UUID.randomUUID()
        val course = UUID.randomUUID()
        val term = UUID.randomUUID()
        assertThrows<AssessmentException> {
            invoke("validateExamination", ExaminationCommand(null, scheme, course, term, Instant.now(), "r"))
        }
        assertThrows<AssessmentException> {
            invoke("validateExamination", ExaminationCommand(INSTITUTION, null, course, term, Instant.now(), "r"))
        }
        assertThrows<AssessmentException> {
            invoke("validateExamination", ExaminationCommand(INSTITUTION, scheme, null, term, Instant.now(), "r"))
        }
        assertThrows<AssessmentException> {
            invoke("validateExamination", ExaminationCommand(INSTITUTION, scheme, course, null, Instant.now(), "r"))
        }
        assertThrows<AssessmentException> {
            invoke("validateExamination", ExaminationCommand(INSTITUTION, scheme, course, term, null, "r"))
        }

        val examination = UUID.randomUUID()
        val student = UUID.randomUUID()
        assertThrows<AssessmentException> {
            invoke("validateMark", MarkCommand(null, examination, student, BigDecimal.ONE, "r"))
        }
        assertThrows<AssessmentException> {
            invoke("validateMark", MarkCommand(INSTITUTION, null, student, BigDecimal.ONE, "r"))
        }
        assertThrows<AssessmentException> {
            invoke("validateMark", MarkCommand(INSTITUTION, examination, null, BigDecimal.ONE, "r"))
        }
        assertThrows<AssessmentException> {
            invoke("validateMark", MarkCommand(INSTITUTION, examination, student, null, "r"))
        }
        invoke("validateMark", MarkCommand(INSTITUTION, examination, student, BigDecimal.ONE, "r"))

        val operator = Authentication.build(
            "operator",
            listOf("institution-operator"),
            mapOf("institution_id" to INSTITUTION.toString())
        )
        assertThrows<AssessmentException> {
            AssessmentService(null).advanceMark(
                operator, null, UUID.randomUUID(), UUID.randomUUID(), "REVIEWED", "valid-key", "reason"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).advanceMark(
                operator, INSTITUTION, null, UUID.randomUUID(), "REVIEWED", "valid-key", "reason"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).advanceMark(
                operator, INSTITUTION, UUID.randomUUID(), null, "REVIEWED", "valid-key", "reason"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).advanceMark(
                operator, INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), null, "valid-key", "reason"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).publish(
                operator, null, UUID.randomUUID(), UUID.randomUUID(), "valid-key", "reason"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).publish(
                operator, INSTITUTION, null, UUID.randomUUID(), "valid-key", "reason"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).publish(
                operator, INSTITUTION, UUID.randomUUID(), null, "valid-key", "reason"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).correctPublished(
                operator, null, UUID.randomUUID(), BigDecimal.ONE, "valid-key", "reason"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).correctPublished(
                operator, INSTITUTION, null, BigDecimal.ONE, "valid-key", "reason"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).correctPublished(
                operator, INSTITUTION, UUID.randomUUID(), null, "valid-key", "reason"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).generateTranscript(
                operator, null, UUID.randomUUID(), "valid-key", "reason"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).generateTranscript(
                operator, INSTITUTION, null, "valid-key", "reason"
            )
        }
        val contextService = AssessmentService(null)
        val correlationId = "00000000-0000-0000-0000-000000000030"
        val traceparent = "00-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbb-01"
        assertThrows<AssessmentException> {
            contextService.publish(
                operator, INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), "valid-key", "reason", correlationId, null
            )
        }
        assertThrows<AssessmentException> {
            contextService.publish(
                operator, INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), "valid-key", "reason", null, traceparent
            )
        }
        assertThrows<AssessmentException> {
            contextService.publish(
                operator, INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), "valid-key", "reason", correlationId, "not-a-trace"
            )
        }
        assertThrows<AssessmentException> {
            contextService.publish(
                operator, INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), "valid-key", "reason", "not-a-uuid", traceparent
            )
        }
        assertThrows<AssessmentException> {
            contextService.correctPublished(
                operator, INSTITUTION, UUID.randomUUID(), BigDecimal.ONE, "valid-key", "reason", correlationId, null
            )
        }
        assertThrows<AssessmentException> {
            contextService.generateTranscript(
                operator, INSTITUTION, UUID.randomUUID(), "valid-key", "reason", correlationId, "not-a-trace"
            )
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).getTranscript(operator, null, UUID.randomUUID(), "reason")
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).getTranscript(operator, INSTITUTION, null, "reason")
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).getResult(operator, null, UUID.randomUUID(), "reason")
        }
        assertThrows<AssessmentException> {
            AssessmentService(null).getResult(operator, INSTITUTION, null, "reason")
        }
    }

    @Test
    fun gradeBoundariesAndPointMappingAreExplicit() {
        assertEquals("F", AssessmentService.grade(BigDecimal.valueOf(40), BigDecimal.valueOf(50), BigDecimal.valueOf(100)))
        assertEquals("E", AssessmentService.grade(BigDecimal.valueOf(59.99), BigDecimal.valueOf(40), BigDecimal.valueOf(100)))
        assertEquals("D", AssessmentService.grade(BigDecimal.valueOf(60), BigDecimal.valueOf(40), BigDecimal.valueOf(100)))
        assertEquals("C", AssessmentService.grade(BigDecimal.valueOf(70), BigDecimal.valueOf(40), BigDecimal.valueOf(100)))
        assertEquals("B", AssessmentService.grade(BigDecimal.valueOf(80), BigDecimal.valueOf(40), BigDecimal.valueOf(100)))
        assertEquals("A", AssessmentService.grade(BigDecimal.valueOf(90), BigDecimal.valueOf(40), BigDecimal.valueOf(100)))
        for (grade in listOf("A", "B", "C", "D", "E", "F")) {
            AssessmentService.gradePoint(grade)
        }
    }

    @Test
    fun weightedValidationHelpersRejectMalformedComponentMarks() {
        invoke(
            "normalizedComponents",
            AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE, BigDecimal.TEN, "r", null)
        )
        for (component in listOf(
            null,
            ComponentWeight(null, BigDecimal.ONE),
            ComponentWeight("x".repeat(101), BigDecimal.ONE),
            ComponentWeight("x", null),
            ComponentWeight("x", BigDecimal.ZERO)
        )) {
            val command = AssessmentSchemeCommand(
                INSTITUTION, "x", BigDecimal.ONE, BigDecimal.TEN, "r", listOf(component)
            )
            assertThrows<AssessmentException> { invoke("normalizedComponents", command) }
        }
        assertEquals(BigDecimal.valueOf(8), invoke("checkedMark", BigDecimal.valueOf(8), BigDecimal.TEN))
        for (invalid in listOf(null, BigDecimal.valueOf(-1), BigDecimal.valueOf(11))) {
            assertThrows<AssessmentException> { invoke("checkedMark", invalid, BigDecimal.TEN) }
        }
    }

    @Test
    fun commandAndViewAccessorsExposeFields() {
        val now = Instant.now()
        val id = UUID.randomUUID()
        val weight = ComponentWeight("written", BigDecimal.valueOf(60))
        assertEquals("written", weight.name)
        assertEquals(BigDecimal.valueOf(60), weight.weight)

        val scheme = AssessmentSchemeCommand(INSTITUTION, "Final", BigDecimal.ONE, BigDecimal.TEN, "setup", listOf(weight))
        assertEquals(INSTITUTION, scheme.institutionId)
        assertEquals("Final", scheme.name)
        assertEquals(BigDecimal.ONE, scheme.passMark)
        assertEquals(BigDecimal.TEN, scheme.maxMark)
        assertEquals("setup", scheme.reason)
        assertEquals(listOf(weight), scheme.components)

        val exam = ExaminationCommand(INSTITUTION, id, id, id, now, "setup")
        assertEquals(INSTITUTION, exam.institutionId)
        assertEquals(id, exam.schemeId)
        assertEquals(id, exam.courseId)
        assertEquals(id, exam.termId)
        assertEquals(now, exam.startsAt)
        assertEquals("setup", exam.reason)

        val mark = MarkCommand(INSTITUTION, id, id, BigDecimal.TEN, "entry", mapOf("written" to BigDecimal.TEN))
        assertEquals(INSTITUTION, mark.institutionId)
        assertEquals(id, mark.examinationId)
        assertEquals(id, mark.studentId)
        assertEquals(BigDecimal.TEN, mark.mark)
        assertEquals("entry", mark.reason)
        assertEquals(mapOf("written" to BigDecimal.TEN), mark.componentMarks)

        val correction = CorrectionCommand(BigDecimal.TEN)
        assertEquals(BigDecimal.TEN, correction.mark)

        val result = ResultView(id, INSTITUTION, id, id, BigDecimal.TEN, "A", BigDecimal.TEN, BigDecimal.TEN, 1, "PUBLISHED")
        assertEquals(id, result.resultId)
        assertEquals(INSTITUTION, result.institutionId)
        assertEquals(id, result.studentId)
        assertEquals(id, result.examinationId)
        assertEquals(BigDecimal.TEN, result.mark)
        assertEquals("A", result.grade)
        assertEquals(BigDecimal.TEN, result.sgpa)
        assertEquals(BigDecimal.TEN, result.cgpa)
        assertEquals(1, result.version)
        assertEquals("PUBLISHED", result.state)

        val transcript = TranscriptView(id, INSTITUTION, id, id, "private://transcripts/$id", now)
        assertEquals(id, transcript.transcriptId)
        assertEquals(INSTITUTION, transcript.institutionId)
        assertEquals(id, transcript.studentId)
        assertEquals(id, transcript.resultVersionId)
        assertEquals("private://transcripts/$id", transcript.documentReference)
        assertEquals(now, transcript.expiresAt)
    }

    companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001")

        private fun invoke(name: String, vararg args: Any?): Any? {
            val signature = when (name) {
                "canAdvance" -> arrayOf<Class<*>>(String::class.java, String::class.java)
                "checkedMark" -> arrayOf<Class<*>>(BigDecimal::class.java, BigDecimal::class.java)
                "isWorkflowState", "requireKey" -> arrayOf<Class<*>>(String::class.java)
                "validateScheme", "normalizedComponents" -> arrayOf<Class<*>>(AssessmentSchemeCommand::class.java)
                "validateExamination" -> arrayOf<Class<*>>(ExaminationCommand::class.java)
                "validateMark" -> arrayOf<Class<*>>(MarkCommand::class.java)
                else -> throw IllegalArgumentException(name)
            }
            val method = AssessmentService::class.java.getDeclaredMethod(name, *signature)
            method.isAccessible = true
            return try {
                method.invoke(null, *args)
            } catch (exception: InvocationTargetException) {
                val cause = exception.cause
                if (cause is RuntimeException) throw cause
                throw exception
            }
        }
    }
}
