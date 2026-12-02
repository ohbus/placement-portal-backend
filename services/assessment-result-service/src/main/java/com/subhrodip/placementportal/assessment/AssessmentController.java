package com.subhrodip.placementportal.assessment;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;

import java.util.Map;
import java.util.UUID;

@Controller("/api/v1/assessment")
@Secured(SecurityRule.IS_AUTHENTICATED)
public final class AssessmentController {
    private final AssessmentService service;

    public AssessmentController(AssessmentService service) {
        this.service = service;
    }

    @Post("/schemes")
    public Map<String, UUID> createScheme(Authentication authentication, @Body AssessmentSchemeCommand command,
                                          @Header("Idempotency-Key") String key) {
        return Map.of("schemeId", service.createScheme(authentication, command, key));
    }

    @Post("/marks")
    public Map<String, UUID> recordMark(Authentication authentication, @Body MarkCommand command,
                                        @Header("Idempotency-Key") String key) {
        return Map.of("markId", service.recordMark(authentication, command, key));
    }

    @Post("/examinations")
    public Map<String, UUID> createExamination(Authentication authentication, @Body ExaminationCommand command,
                                               @Header("Idempotency-Key") String key) {
        return Map.of("examinationId", service.createExamination(authentication, command, key));
    }

    @Post("/marks/{institutionId}/{examinationId}/{studentId}/{targetState}")
    public Map<String, UUID> advanceMark(Authentication authentication, @PathVariable UUID institutionId,
                                         @PathVariable UUID examinationId, @PathVariable UUID studentId,
                                         @PathVariable String targetState, @Header("Idempotency-Key") String key,
                                         @Header("X-Access-Reason") String reason) {
        return Map.of("markId", service.advanceMark(authentication, institutionId, examinationId, studentId,
                targetState, key, reason));
    }

    @Post("/results/{institutionId}/{examinationId}/{studentId}/publish")
    public ResultView publish(Authentication authentication, @PathVariable UUID institutionId,
                              @PathVariable UUID examinationId, @PathVariable UUID studentId,
                              @Header("Idempotency-Key") String key, @Header("X-Access-Reason") String reason,
                              @Header("X-Correlation-Id") @Nullable String correlationId,
                              @Header("traceparent") @Nullable String traceparent) {
        return correlationId == null && traceparent == null
                ? service.publish(authentication, institutionId, examinationId, studentId, key, reason)
                : service.publish(authentication, institutionId, examinationId, studentId, key, reason,
                correlationId, traceparent);
    }

    @Post("/transcripts/{institutionId}/{studentId}")
    public TranscriptView transcript(Authentication authentication, @PathVariable UUID institutionId,
                                    @PathVariable UUID studentId, @Header("Idempotency-Key") String key,
                                    @Header("X-Access-Reason") String reason,
                                    @Header("X-Correlation-Id") @Nullable String correlationId,
                                    @Header("traceparent") @Nullable String traceparent) {
        return correlationId == null && traceparent == null
                ? service.generateTranscript(authentication, institutionId, studentId, key, reason)
                : service.generateTranscript(authentication, institutionId, studentId, key, reason,
                correlationId, traceparent);
    }

    @Get("/results/{institutionId}/{resultId}")
    public ResultView result(Authentication authentication, @PathVariable UUID institutionId,
                             @PathVariable UUID resultId, @Header("X-Access-Reason") String reason) {
        return service.getResult(authentication, institutionId, resultId, reason);
    }

    @Post("/results/{institutionId}/{resultId}/corrections")
    public ResultView correct(Authentication authentication, @PathVariable UUID institutionId,
                              @PathVariable UUID resultId, @Body CorrectionCommand command,
                              @Header("Idempotency-Key") String key, @Header("X-Access-Reason") String reason,
                              @Header("X-Correlation-Id") @Nullable String correlationId,
                              @Header("traceparent") @Nullable String traceparent) {
        return correlationId == null && traceparent == null
                ? service.correctPublished(authentication, institutionId, resultId, command.mark(), key, reason)
                : service.correctPublished(authentication, institutionId, resultId, command.mark(), key, reason,
                correlationId, traceparent);
    }

    @Get("/transcripts/{institutionId}/{transcriptId}")
    public TranscriptView getTranscript(Authentication authentication, @PathVariable UUID institutionId,
                                        @PathVariable UUID transcriptId, @Header("X-Access-Reason") String reason) {
        return service.getTranscript(authentication, institutionId, transcriptId, reason);
    }
}
