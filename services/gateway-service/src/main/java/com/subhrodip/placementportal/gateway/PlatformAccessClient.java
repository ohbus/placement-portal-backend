package com.subhrodip.placementportal.gateway;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;

import io.micronaut.core.annotation.Nullable;
import java.util.Map;
import java.util.UUID;

@Client(value = "${PLATFORM_ACCESS_URL:http://localhost:8081}", path = "/api/v1")
public interface PlatformAccessClient {
    @Get("/readiness")
    HttpResponse<Map<String, String>> readiness();

    @Get("/topology/institutions")
    HttpResponse<InstitutionPage> listInstitutions(
            @Header("Authorization") @Nullable String authorization,
            @Header("X-Correlation-Id") String correlationId,
            @Header("traceparent") String traceparent,
            @Header("X-Access-Reason") @Nullable String reason,
            @QueryValue("limit") @Nullable Integer limit,
            @QueryValue("cursor") @Nullable String cursor);

    @Post("/topology/institutions")
    HttpResponse<Institution> createInstitution(
            @Header("Authorization") @Nullable String authorization,
            @Header("Idempotency-Key") String idempotencyKey,
            @Header("X-Correlation-Id") String correlationId,
            @Header("traceparent") String traceparent,
            @Header("X-Access-Reason") @Nullable String reason,
            @Body InstitutionCommand command);

    @Get("/topology/campuses")
    HttpResponse<CampusPage> listCampuses(@Header("Authorization") @Nullable String authorization,
                                           @Header("X-Correlation-Id") String correlationId,
                                           @Header("traceparent") String traceparent,
                                           @Header("X-Access-Reason") @Nullable String reason,
                                           @QueryValue UUID institutionId, @QueryValue @Nullable Integer limit,
                                           @QueryValue @Nullable String cursor);

    @Post("/topology/campuses")
    HttpResponse<Campus> createCampus(@Header("Authorization") @Nullable String authorization,
                                       @Header("Idempotency-Key") String idempotencyKey,
                                       @Header("X-Correlation-Id") String correlationId,
                                       @Header("traceparent") String traceparent,
                                       @Body CampusCommand command);

    @Get("/topology/departments")
    HttpResponse<DepartmentPage> listDepartments(@Header("Authorization") @Nullable String authorization,
                                                  @Header("X-Correlation-Id") String correlationId,
                                                  @Header("traceparent") String traceparent,
                                                  @Header("X-Access-Reason") @Nullable String reason,
                                                  @QueryValue UUID institutionId, @QueryValue @Nullable Integer limit,
                                                  @QueryValue @Nullable String cursor);

    @Post("/topology/departments")
    HttpResponse<Department> createDepartment(@Header("Authorization") @Nullable String authorization,
                                               @Header("Idempotency-Key") String idempotencyKey,
                                               @Header("X-Correlation-Id") String correlationId,
                                               @Header("traceparent") String traceparent,
                                               @Body DepartmentCommand command);

    @Get("/topology/relationships")
    HttpResponse<RelationshipPage> listRelationships(@Header("Authorization") @Nullable String authorization,
                                                     @Header("X-Correlation-Id") String correlationId,
                                                     @Header("traceparent") String traceparent,
                                                     @Header("X-Access-Reason") @Nullable String reason,
                                                     @QueryValue UUID institutionId, @QueryValue @Nullable Integer limit,
                                                     @QueryValue @Nullable String cursor);

    @Get("/admin/audit")
    HttpResponse<AuditPage> searchAudit(@Header("Authorization") @Nullable String authorization,
                                        @Header("X-Correlation-Id") String correlationId,
                                        @Header("traceparent") String traceparent,
                                        @Header("X-Access-Reason") @Nullable String reason,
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
                                        @QueryValue("scope") @Nullable String scope);

    @Post("/topology/relationships")
    HttpResponse<Relationship> createRelationship(@Header("Authorization") @Nullable String authorization,
                                                  @Header("Idempotency-Key") String idempotencyKey,
                                                  @Header("X-Correlation-Id") String correlationId,
                                                  @Header("traceparent") String traceparent,
                                                  @Body RelationshipCommand command);
}
