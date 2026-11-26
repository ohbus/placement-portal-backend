package com.subhrodip.placementportal.gateway;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

import java.util.UUID;

@Controller("/api/v1/admin")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
public final class AdminGatewayController {
    private final PlatformAccessClient platformAccessClient;

    public AdminGatewayController(PlatformAccessClient platformAccessClient) {
        this.platformAccessClient = platformAccessClient;
    }

    @Get("/audit")
    public HttpResponse<AuditPage> searchAudit(
            HttpRequest<?> request,
            @QueryValue(value = "limit", defaultValue = "25") int limit,
            @QueryValue("cursor") @Nullable String cursor,
            @QueryValue("from") String from,
            @QueryValue("to") String to,
            @QueryValue("actorIssuer") @Nullable String actorIssuer,
            @QueryValue("actorSubject") @Nullable String actorSubject,
            @QueryValue("action") @Nullable String action,
            @QueryValue("outcome") @Nullable String outcome,
            @QueryValue("correlationId") @Nullable UUID auditCorrelationId,
            @QueryValue("traceparent") @Nullable String auditTraceparent,
            @QueryValue("institutionId") @Nullable UUID institutionId,
            @QueryValue("scope") @Nullable String scope,
            @Header("X-Access-Reason") @Nullable String reason) {
        return platformAccessClient.searchAudit(
                request.getHeaders().get("Authorization"),
                request.getHeaders().get("X-Correlation-Id"),
                request.getHeaders().get("traceparent"),
                reason,
                limit,
                cursor,
                from,
                to,
                actorIssuer,
                actorSubject,
                action,
                outcome,
                auditCorrelationId,
                auditTraceparent,
                institutionId,
                scope);
    }
}
