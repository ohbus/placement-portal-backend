package com.subhrodip.placementportal.access;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;

import java.util.UUID;

@Controller("/api/v1/topology")
@Secured(SecurityRule.IS_AUTHENTICATED)
public final class InstitutionController {
    private final InstitutionService institutionService;

    public InstitutionController(InstitutionService institutionService) {
        this.institutionService = institutionService;
    }

    @Get("/institutions")
    public HttpResponse<?> list(
            Authentication authentication,
            @Header("X-Correlation-Id") String correlationId,
            @Header("X-Access-Reason") String reason,
            @QueryValue("limit") Integer limit,
            @QueryValue("cursor") String cursor) {
        try {
            return HttpResponse.ok(institutionService.list(authentication, limit == null ? 25 : limit, cursor, reason));
        } catch (AuthorizationService.AccessDeniedException e) {
            institutionService.recordDenied(authentication, "topology.institution.list", reason, parseCorrelation(correlationId), null);
            return HttpResponse.status(HttpStatus.FORBIDDEN)
                    .contentType("application/problem+json")
                    .body(ProblemDetails.of(HttpStatus.FORBIDDEN, e.getMessage(), correlationId));
        } catch (InstitutionService.InvalidRequestException e) {
            return HttpResponse.badRequest(ProblemDetails.of(HttpStatus.BAD_REQUEST, e.getMessage(), correlationId));
        }
    }

    @Post("/institutions")
    public HttpResponse<?> create(
            Authentication authentication,
            @Header("Idempotency-Key") String idempotencyKey,
            @Header("X-Correlation-Id") String correlationId,
            @Header("traceparent") String traceparent,
            @Body InstitutionCommand command) {
        try {
            UUID requestCorrelation = parseCorrelation(correlationId);
            InstitutionService.CreateResult result = institutionService.create(
                    authentication,
                    command,
                    idempotencyKey,
                    requestCorrelation,
                    requestCorrelation,
                    traceparent);
            return HttpResponse.created(result.institution());
        } catch (AuthorizationService.AccessDeniedException e) {
            institutionService.recordDenied(authentication, "topology.institution.create", command == null ? null : command.reason(),
                    parseCorrelation(correlationId), traceparent);
            return HttpResponse.status(HttpStatus.FORBIDDEN)
                    .contentType("application/problem+json")
                    .body(ProblemDetails.of(HttpStatus.FORBIDDEN, e.getMessage(), correlationId));
        } catch (InstitutionService.ConflictException e) {
            return HttpResponse.status(HttpStatus.CONFLICT)
                    .contentType("application/problem+json")
                    .body(ProblemDetails.of(HttpStatus.CONFLICT, e.getMessage(), correlationId));
        } catch (InstitutionService.InvalidRequestException e) {
            return HttpResponse.badRequest(ProblemDetails.of(HttpStatus.BAD_REQUEST, e.getMessage(), correlationId));
        }
    }

    private static UUID parseCorrelation(String value) {
        if (value == null || value.isBlank()) {
            return UUID.randomUUID();
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return UUID.randomUUID();
        }
    }
}
