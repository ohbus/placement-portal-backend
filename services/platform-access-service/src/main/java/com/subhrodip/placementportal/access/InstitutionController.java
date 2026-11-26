package com.subhrodip.placementportal.access;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

@Controller("/api/v1/topology")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
public final class InstitutionController {
    private final InstitutionService institutionService;

    public InstitutionController(InstitutionService institutionService) {
        this.institutionService = institutionService;
    }

    @Get("/institutions")
    public HttpResponse<?> list(
            Authentication authentication,
            @Header("X-Correlation-Id") String correlationId,
            @Header("traceparent") String traceparent,
            @Header("X-Access-Reason") @Nullable String reason,
            @QueryValue("limit") @Nullable Integer limit,
            @QueryValue("cursor") @Nullable String cursor) {
        PlatformContextValidator.Validation context = PlatformContextValidator.validate(correlationId, traceparent);
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context);
        }
        try {
            return HttpResponse.ok(institutionService.list(authentication, limit == null ? 25 : limit, cursor, reason,
                    context.correlationId(), traceparent));
        } catch (AuthorizationService.AccessDeniedException e) {
            if (e.error() != PlatformError.INVALID_REQUEST && e.error() != PlatformError.INVALID_TOKEN) {
                institutionService.recordDenied(authentication, "topology.institution.list", reason,
                        context.correlationId(), traceparent);
            }
            return HttpResponse.status(e.error().status())
                    .contentType("application/problem+json")
                    .body(PlatformProblemDetails.of(e.error(), context.correlationId()));
        } catch (InstitutionService.InvalidRequestException e) {
            return HttpResponse.status(e.error().status())
                    .contentType("application/problem+json")
                    .body(PlatformProblemDetails.of(e.error(), context.correlationId()));
        }
    }

    @Post("/institutions")
    public HttpResponse<?> create(
            Authentication authentication,
            @Header("Idempotency-Key") String idempotencyKey,
            @Header("X-Correlation-Id") String correlationId,
            @Header("traceparent") String traceparent,
            @Body InstitutionCommand command) {
        PlatformContextValidator.Validation context = PlatformContextValidator.validate(correlationId, traceparent);
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context);
        }
        if (command == null || !TopologyCommandBoundary.hasRecentMfa(command.mfaAssurance())) {
            return TopologyCommandBoundary.invalidMfa(context.correlationId());
        }
        try {
            InstitutionService.CreateResult result = institutionService.create(
                    authentication,
                    command,
                    idempotencyKey,
                    context.correlationId(),
                    context.correlationId(),
                    traceparent);
            return HttpResponse.created(result.institution());
        } catch (AuthorizationService.AccessDeniedException e) {
            if (e.error() != PlatformError.INVALID_REQUEST && e.error() != PlatformError.INVALID_TOKEN) {
                institutionService.recordDenied(authentication, "topology.institution.create", command == null ? null : command.reason(),
                        context.correlationId(), traceparent);
            }
            return HttpResponse.status(e.error().status())
                    .contentType("application/problem+json")
                    .body(PlatformProblemDetails.of(e.error(), context.correlationId()));
        } catch (InstitutionService.ConflictException e) {
            return HttpResponse.status(HttpStatus.CONFLICT)
                    .contentType("application/problem+json")
                    .body(PlatformProblemDetails.of(e.error(), context.correlationId()));
        } catch (InstitutionService.InvalidRequestException e) {
            return HttpResponse.status(e.error().status())
                    .contentType("application/problem+json")
                    .body(PlatformProblemDetails.of(e.error(), context.correlationId()));
        }
    }
}
