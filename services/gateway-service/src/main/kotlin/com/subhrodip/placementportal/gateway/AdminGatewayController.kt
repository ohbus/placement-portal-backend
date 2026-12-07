package com.subhrodip.placementportal.gateway

import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.QueryValue
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import java.util.UUID

@Controller("/api/v1/admin")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
class AdminGatewayController(private val platformAccessClient: PlatformAccessClient) {
    @Get("/audit")
    fun searchAudit(
        request: HttpRequest<*>,
        @QueryValue(value = "limit", defaultValue = "25") limit: Int,
        @QueryValue("cursor") @Nullable cursor: String?,
        @QueryValue("from") from: String,
        @QueryValue("to") to: String,
        @QueryValue("actorIssuer") @Nullable actorIssuer: String?,
        @QueryValue("actorSubject") @Nullable actorSubject: String?,
        @QueryValue("action") @Nullable action: String?,
        @QueryValue("outcome") @Nullable outcome: String?,
        @QueryValue("correlationId") @Nullable auditCorrelationId: UUID?,
        @QueryValue("traceparent") @Nullable auditTraceparent: String?,
        @QueryValue("institutionId") @Nullable institutionId: UUID?,
        @QueryValue("scope") @Nullable scope: String?,
        @Header("X-Access-Reason") @Nullable reason: String?
    ): HttpResponse<AuditPage> {
        return platformAccessClient.searchAudit(
            request.headers["Authorization"],
            request.headers["X-Correlation-Id"].orEmpty(),
            request.headers["traceparent"].orEmpty(),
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
            scope
        )
    }
}
