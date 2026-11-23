package com.subhrodip.placementportal.gateway;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;

import io.micronaut.core.annotation.Nullable;

@Controller("/api/v1/topology")
@Secured(SecurityRule.IS_AUTHENTICATED)
public final class TopologyGatewayController {
    private final PlatformAccessClient platformAccessClient;

    public TopologyGatewayController(PlatformAccessClient platformAccessClient) {
        this.platformAccessClient = platformAccessClient;
    }

    @Get("/institutions")
    public HttpResponse<InstitutionPage> listInstitutions(
            HttpRequest<?> request,
            @QueryValue("limit") @Nullable Integer limit,
            @QueryValue("cursor") @Nullable String cursor) {
        return platformAccessClient.listInstitutions(
                request.getHeaders().get("Authorization"),
                request.getHeaders().get("X-Correlation-Id"),
                request.getHeaders().get("traceparent"),
                request.getHeaders().get("X-Access-Reason"),
                limit,
                cursor);
    }

    @Post("/institutions")
    public HttpResponse<Institution> createInstitution(
            HttpRequest<?> request,
            @Header("Idempotency-Key") String idempotencyKey,
            @Body InstitutionCommand command) {
        return platformAccessClient.createInstitution(
                request.getHeaders().get("Authorization"),
                idempotencyKey,
                request.getHeaders().get("X-Correlation-Id"),
                request.getHeaders().get("traceparent"),
                command.reason(),
                command);
    }
}
