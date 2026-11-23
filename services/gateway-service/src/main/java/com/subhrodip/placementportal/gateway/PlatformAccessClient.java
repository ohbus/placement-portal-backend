package com.subhrodip.placementportal.gateway;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;

import io.micronaut.core.annotation.Nullable;

@Client(id = "platform-access", path = "/api/v1")
public interface PlatformAccessClient {
    @Get("/topology/institutions")
    HttpResponse<InstitutionPage> listInstitutions(
            @Header("Authorization") @Nullable String authorization,
            @Header("X-Correlation-Id") String correlationId,
            @Header("traceparent") String traceparent,
            @Header("X-Access-Reason") String reason,
            @QueryValue("limit") @Nullable Integer limit,
            @QueryValue("cursor") @Nullable String cursor);

    @Post("/topology/institutions")
    HttpResponse<Institution> createInstitution(
            @Header("Authorization") @Nullable String authorization,
            @Header("Idempotency-Key") String idempotencyKey,
            @Header("X-Correlation-Id") String correlationId,
            @Header("traceparent") String traceparent,
            @Header("X-Access-Reason") String reason,
            @Body InstitutionCommand command);
}
