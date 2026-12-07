package com.subhrodip.placementportal.assessment

import io.micronaut.core.annotation.Nullable
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import java.util.UUID

@Controller("/api/v1/assessment")
@ExecuteOn(TaskExecutors.BLOCKING)
@Secured(SecurityRule.IS_AUTHENTICATED)
class AssessmentController(private val service: AssessmentService) {
    @Post("/schemes")
    fun createScheme(authentication: Authentication, @Body command: AssessmentSchemeCommand, @Header("Idempotency-Key") key: String): Map<String, UUID> =
        mapOf("schemeId" to service.createScheme(authentication, command, key))

    @Post("/marks")
    fun recordMark(authentication: Authentication, @Body command: MarkCommand, @Header("Idempotency-Key") key: String): Map<String, UUID> =
        mapOf("markId" to service.recordMark(authentication, command, key))

    @Post("/examinations")
    fun createExamination(authentication: Authentication, @Body command: ExaminationCommand, @Header("Idempotency-Key") key: String): Map<String, UUID> =
        mapOf("examinationId" to service.createExamination(authentication, command, key))

    @Post("/marks/{institutionId}/{examinationId}/{studentId}/{targetState}")
    fun advanceMark(authentication: Authentication, @PathVariable institutionId: UUID, @PathVariable examinationId: UUID,
                    @PathVariable studentId: UUID, @PathVariable targetState: String, @Header("Idempotency-Key") key: String,
                    @Header("X-Access-Reason") reason: String): Map<String, UUID> =
        mapOf("markId" to service.advanceMark(authentication, institutionId, examinationId, studentId, targetState, key, reason))

    @Post("/results/{institutionId}/{examinationId}/{studentId}/publish")
    fun publish(authentication: Authentication, @PathVariable institutionId: UUID, @PathVariable examinationId: UUID,
                @PathVariable studentId: UUID, @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") reason: String,
                @Header("X-Correlation-Id") @Nullable correlationId: String?, @Header("traceparent") @Nullable traceparent: String?): ResultView =
        service.publish(authentication, institutionId, examinationId, studentId, key, reason, correlationId, traceparent)

    @Post("/transcripts/{institutionId}/{studentId}")
    fun transcript(authentication: Authentication, @PathVariable institutionId: UUID, @PathVariable studentId: UUID,
                   @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") reason: String,
                   @Header("X-Correlation-Id") @Nullable correlationId: String?, @Header("traceparent") @Nullable traceparent: String?): TranscriptView =
        service.generateTranscript(authentication, institutionId, studentId, key, reason, correlationId, traceparent)

    @Get("/results/{institutionId}/{resultId}")
    fun result(authentication: Authentication, @PathVariable institutionId: UUID, @PathVariable resultId: UUID,
               @Header("X-Access-Reason") reason: String): ResultView = service.getResult(authentication, institutionId, resultId, reason)

    @Post("/results/{institutionId}/{resultId}/corrections")
    fun correct(authentication: Authentication, @PathVariable institutionId: UUID, @PathVariable resultId: UUID,
                @Body command: CorrectionCommand, @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") reason: String,
                @Header("X-Correlation-Id") @Nullable correlationId: String?, @Header("traceparent") @Nullable traceparent: String?): ResultView =
        service.correctPublished(authentication, institutionId, resultId, command.mark, key, reason, correlationId, traceparent)

    @Get("/transcripts/{institutionId}/{transcriptId}")
    fun getTranscript(authentication: Authentication, @PathVariable institutionId: UUID, @PathVariable transcriptId: UUID,
                      @Header("X-Access-Reason") reason: String): TranscriptView = service.getTranscript(authentication, institutionId, transcriptId, reason)
}
