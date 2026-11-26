package com.subhrodip.placementportal.access;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;

import java.util.UUID;

@Controller("/api/v1/admin/audit")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
public final class AuditController {
    private final AuditSearchService service;

    public AuditController(AuditSearchService service) {
        this.service = service;
    }

    @Get
    public HttpResponse<?> search(Authentication authentication,
                                  @QueryValue(defaultValue = "25") int limit,
                                  @QueryValue @Nullable String cursor,
                                  @QueryValue String from,
                                  @QueryValue String to,
                                  @QueryValue @Nullable String actorIssuer,
                                  @QueryValue @Nullable String actorSubject,
                                  @QueryValue @Nullable String action,
                                  @QueryValue @Nullable String outcome,
                                  @QueryValue @Nullable UUID correlationId,
                                  @QueryValue @Nullable String traceparent,
                                  @QueryValue @Nullable UUID institutionId,
                                  @QueryValue @Nullable String scope,
                                  @Header("X-Access-Reason") @Nullable String reason,
                                  @Header("X-Correlation-Id") @Nullable String requestCorrelation,
                                  @Header("traceparent") @Nullable String requestTraceparent) {
        PlatformContextValidator.Validation context = PlatformContextValidator.validate(requestCorrelation, requestTraceparent);
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context);
        }
        UUID correlation = context.correlationId();
        try {
            return HttpResponse.ok(service.search(authentication, limit, cursor, from, to, actorIssuer, actorSubject,
                    action, outcome, correlationId, traceparent, institutionId, scope, reason, correlation,
                    requestTraceparent));
        } catch (AuthorizationService.AccessDeniedException exception) {
            if (exception.error() != PlatformError.INVALID_TOKEN
                    && exception.error() != PlatformError.INVALID_REQUEST) {
                service.recordDenied(authentication, reason, correlation, requestTraceparent);
            }
            return HttpResponse.status(exception.error().status())
                    .contentType("application/problem+json")
                    .body(PlatformProblemDetails.of(exception.error(), correlation));
        } catch (PlatformException exception) {
            return HttpResponse.status(exception.error().status())
                    .contentType("application/problem+json")
                    .body(PlatformProblemDetails.of(exception.error(), correlation));
        }
    }

}
