package com.subhrodip.placementportal.assessment

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

class AssessmentControllerTest {
    private val operator = Authentication.build(
        "operator",
        listOf("institution-operator"),
        mapOf("institution_id" to INSTITUTION.toString(), "mfa_assurance" to "MFA_RECENT")
    )
    private val controller = AssessmentController(StubAssessmentService())

    @Test
    fun exposesHealthAndDelegatesCommands() {
        assertEquals("UP", HealthController().health()["status"])
        val result = UUID.fromString("00000000-0000-0000-0000-000000000004")
        assertEquals(
            result,
            controller.createScheme(
                operator,
                AssessmentSchemeCommand(INSTITUTION, "Final", BigDecimal.ONE, BigDecimal.TEN, "setup"),
                "key-1234"
            )["schemeId"]
        )
        assertEquals(
            result,
            controller.createExamination(
                operator,
                ExaminationCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Instant.now(), "setup"),
                "key-1235"
            )["examinationId"]
        )
        assertEquals(
            result,
            controller.recordMark(
                operator,
                MarkCommand(INSTITUTION, EXAMINATION, STUDENT, BigDecimal.ONE, "entry"),
                "key-1236"
            )["markId"]
        )
        assertEquals(
            result,
            controller.advanceMark(
                operator, INSTITUTION, EXAMINATION, STUDENT,
                "REVIEWED", "key-1237", "review"
            )["markId"]
        )
        assertEquals(
            result,
            controller.publish(
                operator, INSTITUTION, EXAMINATION, STUDENT,
                "key-1238", "publish", null, null
            ).resultId
        )
        assertEquals(
            result,
            controller.transcript(
                operator, INSTITUTION, STUDENT,
                "key-1239", "download", null, null
            ).transcriptId
        )
        assertEquals(result, controller.result(operator, INSTITUTION, result, "read").resultId)
        assertEquals(
            result,
            controller.correct(
                operator, INSTITUTION, result,
                CorrectionCommand(BigDecimal.ONE), "key-1240", "correction", null, null
            ).resultId
        )
        assertEquals(result, controller.getTranscript(operator, INSTITUTION, result, "download").transcriptId)
        val correlationId = "00000000-0000-0000-0000-000000000030"
        val traceparent = "00-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbb-01"
        assertEquals(
            result,
            controller.publish(
                operator, INSTITUTION, EXAMINATION, STUDENT,
                "key-1241", "publish", correlationId, traceparent
            ).resultId
        )
        assertEquals(
            result,
            controller.transcript(
                operator, INSTITUTION, STUDENT,
                "key-1242", "download", correlationId, traceparent
            ).transcriptId
        )
        assertEquals(
            result,
            controller.correct(
                operator, INSTITUTION, result,
                CorrectionCommand(BigDecimal.ONE), "key-1243", "correction", correlationId,
                traceparent
            ).resultId
        )
    }

    private class StubAssessmentService : AssessmentService(null) {
        override fun createScheme(authentication: Authentication?, command: AssessmentSchemeCommand?, idempotencyKey: String?): UUID =
            UUID.fromString("00000000-0000-0000-0000-000000000004")

        override fun createExamination(authentication: Authentication?, command: ExaminationCommand?, idempotencyKey: String?): UUID =
            UUID.fromString("00000000-0000-0000-0000-000000000004")

        override fun recordMark(authentication: Authentication?, command: MarkCommand?, idempotencyKey: String?): UUID =
            UUID.fromString("00000000-0000-0000-0000-000000000004")

        override fun advanceMark(
            authentication: Authentication?,
            institutionId: UUID?,
            examinationId: UUID?,
            studentId: UUID?,
            targetState: String?,
            idempotencyKey: String?,
            reason: String?
        ): UUID = UUID.fromString("00000000-0000-0000-0000-000000000004")

        override fun publish(
            authentication: Authentication?,
            institutionId: UUID?,
            examinationId: UUID?,
            studentId: UUID?,
            idempotencyKey: String?,
            reason: String?,
            correlationId: String?,
            traceparent: String?
        ): ResultView = result()

        override fun generateTranscript(
            authentication: Authentication?,
            institutionId: UUID?,
            studentId: UUID?,
            idempotencyKey: String?,
            reason: String?,
            correlationId: String?,
            traceparent: String?
        ): TranscriptView = transcript()

        override fun getResult(
            authentication: Authentication?,
            institutionId: UUID?,
            resultId: UUID?,
            reason: String?
        ): ResultView = result()

        override fun correctPublished(
            authentication: Authentication?,
            institutionId: UUID?,
            resultId: UUID?,
            correctedMark: BigDecimal?,
            idempotencyKey: String?,
            reason: String?,
            correlationId: String?,
            traceparent: String?
        ): ResultView = result()

        override fun getTranscript(
            authentication: Authentication?,
            institutionId: UUID?,
            transcriptId: UUID?,
            reason: String?
        ): TranscriptView = transcript()

        private fun result(): ResultView = ResultView(
            UUID.fromString("00000000-0000-0000-0000-000000000004"),
            INSTITUTION,
            STUDENT,
            EXAMINATION,
            BigDecimal.ONE,
            "A",
            BigDecimal.TEN,
            BigDecimal.TEN,
            1,
            "PUBLISHED"
        )

        private fun transcript(): TranscriptView = TranscriptView(
            UUID.fromString("00000000-0000-0000-0000-000000000004"),
            INSTITUTION,
            STUDENT,
            UUID.randomUUID(),
            "private://transcript",
            Instant.now().plusSeconds(300)
        )
    }

    companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001")
        private val EXAMINATION = UUID.fromString("00000000-0000-0000-0000-000000000002")
        private val STUDENT = UUID.fromString("00000000-0000-0000-0000-000000000003")
    }
}
