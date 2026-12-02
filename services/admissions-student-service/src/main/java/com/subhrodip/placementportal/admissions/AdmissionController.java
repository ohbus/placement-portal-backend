package com.subhrodip.placementportal.admissions;

import com.subhrodip.placementportal.errors.ProblemDetails;
import com.subhrodip.placementportal.errors.ProblemDetailsFactory;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

import java.util.UUID;

@Controller("/api/v1")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
public final class AdmissionController {
    private static final ProblemDetailsFactory PROBLEMS = new ProblemDetailsFactory();
    private final AdmissionService service;

    public AdmissionController(AdmissionService service) {
        this.service = service;
    }

    @Post("/admissions/cycles")
    public HttpResponse<?> createCycle(Authentication authentication,
                                       @Header("Idempotency-Key") String idempotencyKey,
                                       @Header("X-Access-Reason") @Nullable String reason,
                                       @Header("X-Correlation-Id") @Nullable String correlation,
                                       @Body AdmissionCycleCommand command) {
        return execute(correlation, () -> HttpResponse.created(service.createCycle(authentication, command,
                idempotencyKey, reason, correlationId(correlation))));
    }

    @Post("/applications")
    public HttpResponse<?> submit(Authentication authentication,
                                  @Header("Idempotency-Key") String idempotencyKey,
                                  @Header("X-Access-Reason") @Nullable String reason,
                                  @Header("X-Correlation-Id") @Nullable String correlation,
                                  @Header("traceparent") @Nullable String traceparent,
                                  @Body ApplicationCommand command) {
        return execute(correlation, () -> HttpResponse.created(service.submit(authentication, command,
                idempotencyKey, reason, correlationId(correlation), traceparent)));
    }

    @Get("/applications/{applicationId}")
    public HttpResponse<?> get(Authentication authentication, @PathVariable UUID applicationId,
                               @Header("X-Access-Reason") @Nullable String reason,
                               @Header("X-Correlation-Id") @Nullable String correlation) {
        return execute(correlation, () -> HttpResponse.ok(service.get(authentication,
                institutionFrom(authentication), applicationId, reason)));
    }

    @Post("/enrolments")
    public HttpResponse<?> enrol(Authentication authentication,
                                 @Header("Idempotency-Key") String idempotencyKey,
                                 @Header("X-Access-Reason") @Nullable String reason,
                                 @Header("X-Correlation-Id") @Nullable String correlation,
                                 @Header("traceparent") @Nullable String traceparent,
                                 @Body EnrolmentCommand command) {
        return execute(correlation, () -> HttpResponse.created(service.enrol(authentication, command,
                idempotencyKey, reason, correlationId(correlation), traceparent)));
    }

    HttpResponse<?> enrol(Authentication authentication, String idempotencyKey, String reason,
                          String correlation, EnrolmentCommand command) {
        return enrol(authentication, idempotencyKey, reason, correlation, null, command);
    }

    @Post("/applications/{applicationId}/transitions")
    public HttpResponse<?> transition(Authentication authentication, @PathVariable UUID applicationId,
                                      @Header("Idempotency-Key") String idempotencyKey,
                                      @Header("X-Access-Reason") @Nullable String reason,
                                      @Header("X-Correlation-Id") @Nullable String correlation,
                                      @Header("traceparent") @Nullable String traceparent,
                                      @Body ApplicationTransitionCommand command) {
        return execute(correlation, () -> HttpResponse.ok(service.transition(authentication, applicationId, command,
                idempotencyKey, reason, correlationId(correlation), traceparent)));
    }

    HttpResponse<?> transition(Authentication authentication, UUID applicationId, String idempotencyKey,
                               String reason, String correlation, ApplicationTransitionCommand command) {
        return transition(authentication, applicationId, idempotencyKey, reason, correlation, null, command);
    }

    private static UUID institutionFrom(Authentication authentication) {
        Object value = authentication == null ? null : authentication.getAttributes().get("institution_id");
        if (value == null) {
            throw new AdmissionException(AdmissionError.ACCESS_DENIED);
        }
        try {
            return UUID.fromString(value.toString());
        } catch (IllegalArgumentException exception) {
            throw new AdmissionException(AdmissionError.ACCESS_DENIED);
        }
    }

    private static UUID correlationId(String value) {
        if (value == null || value.isBlank()) {
            return UUID.randomUUID();
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException exception) {
            throw new AdmissionException(AdmissionError.INVALID_REQUEST);
        }
    }

    private static HttpResponse<?> execute(String correlation, Work work) {
        try {
            return work.run();
        } catch (AdmissionException exception) {
            UUID id = correlationIdOrRandom(correlation);
            ProblemDetails problem = PROBLEMS.create(exception.error().definition(), id);
            return HttpResponse.status(exception.error().status()).contentType("application/problem+json").body(problem);
        } catch (RuntimeException exception) {
            UUID id = correlationIdOrRandom(correlation);
            ProblemDetails problem = PROBLEMS.create(AdmissionError.UNEXPECTED.definition(), id);
            return HttpResponse.status(HttpStatus.INTERNAL_SERVER_ERROR).contentType("application/problem+json").body(problem);
        }
    }

    private static UUID correlationIdOrRandom(String value) {
        try {
            return correlationId(value);
        } catch (AdmissionException exception) {
            return UUID.randomUUID();
        }
    }

    @FunctionalInterface
    private interface Work {
        HttpResponse<?> run();
    }
}
