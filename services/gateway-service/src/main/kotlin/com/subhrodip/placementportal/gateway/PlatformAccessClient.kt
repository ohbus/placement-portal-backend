package com.subhrodip.placementportal.gateway

import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.client.annotation.Client
import java.util.UUID

@Client(value = "\${PLATFORM_ACCESS_URL:http://localhost:8081}", path = "/api/v1")
interface PlatformAccessClient {
    @Get("/readiness")
    fun readiness(): HttpResponse<Map<String, String>>

    @Get("/topology/institutions")
    fun listInstitutions(@Header("Authorization") @Nullable authorization: String?, @Header("X-Correlation-Id") correlationId: String, @Header("traceparent") traceparent: String, @Header("X-Access-Reason") @Nullable reason: String?, @QueryValue("limit") @Nullable limit: Int?, @QueryValue("cursor") @Nullable cursor: String?): HttpResponse<InstitutionPage>

    @Post("/topology/institutions")
    fun createInstitution(@Header("Authorization") @Nullable authorization: String?, @Header("Idempotency-Key") idempotencyKey: String, @Header("X-Correlation-Id") correlationId: String, @Header("traceparent") traceparent: String, @Header("X-Access-Reason") @Nullable reason: String?, @Body command: InstitutionCommand): HttpResponse<Institution>

    @Get("/topology/campuses")
    fun listCampuses(@Header("Authorization") @Nullable authorization: String?, @Header("X-Correlation-Id") correlationId: String, @Header("traceparent") traceparent: String, @Header("X-Access-Reason") @Nullable reason: String?, @QueryValue institutionId: UUID, @QueryValue @Nullable limit: Int?, @QueryValue @Nullable cursor: String?): HttpResponse<CampusPage>

    @Post("/topology/campuses")
    fun createCampus(@Header("Authorization") @Nullable authorization: String?, @Header("Idempotency-Key") idempotencyKey: String, @Header("X-Correlation-Id") correlationId: String, @Header("traceparent") traceparent: String, @Body command: CampusCommand): HttpResponse<Campus>

    @Get("/topology/departments")
    fun listDepartments(@Header("Authorization") @Nullable authorization: String?, @Header("X-Correlation-Id") correlationId: String, @Header("traceparent") traceparent: String, @Header("X-Access-Reason") @Nullable reason: String?, @QueryValue institutionId: UUID, @QueryValue @Nullable limit: Int?, @QueryValue @Nullable cursor: String?): HttpResponse<DepartmentPage>

    @Post("/topology/departments")
    fun createDepartment(@Header("Authorization") @Nullable authorization: String?, @Header("Idempotency-Key") idempotencyKey: String, @Header("X-Correlation-Id") correlationId: String, @Header("traceparent") traceparent: String, @Body command: DepartmentCommand): HttpResponse<Department>

    @Get("/topology/relationships")
    fun listRelationships(@Header("Authorization") @Nullable authorization: String?, @Header("X-Correlation-Id") correlationId: String, @Header("traceparent") traceparent: String, @Header("X-Access-Reason") @Nullable reason: String?, @QueryValue institutionId: UUID, @QueryValue @Nullable limit: Int?, @QueryValue @Nullable cursor: String?): HttpResponse<RelationshipPage>

    @Get("/admin/audit")
    fun searchAudit(@Header("Authorization") @Nullable authorization: String?, @Header("X-Correlation-Id") correlationId: String, @Header("traceparent") traceparent: String, @Header("X-Access-Reason") @Nullable reason: String?, @QueryValue(value = "limit", defaultValue = "25") limit: Int, @QueryValue("cursor") @Nullable cursor: String?, @QueryValue("from") from: String, @QueryValue("to") to: String, @QueryValue("actorIssuer") @Nullable actorIssuer: String?, @QueryValue("actorSubject") @Nullable actorSubject: String?, @QueryValue("action") @Nullable action: String?, @QueryValue("outcome") @Nullable outcome: String?, @QueryValue("correlationId") @Nullable auditCorrelationId: UUID?, @QueryValue("traceparent") @Nullable auditTraceparent: String?, @QueryValue("institutionId") @Nullable institutionId: UUID?, @QueryValue("scope") @Nullable scope: String?): HttpResponse<AuditPage>

    @Post("/topology/relationships")
    fun createRelationship(@Header("Authorization") @Nullable authorization: String?, @Header("Idempotency-Key") idempotencyKey: String, @Header("X-Correlation-Id") correlationId: String, @Header("traceparent") traceparent: String, @Body command: RelationshipCommand): HttpResponse<Relationship>
}
