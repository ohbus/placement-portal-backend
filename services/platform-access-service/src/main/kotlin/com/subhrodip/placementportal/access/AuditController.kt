package com.subhrodip.placementportal.access

import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.QueryValue
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import java.util.UUID

@Controller("/api/v1/admin/audit")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
class AuditController(private val service: AuditSearchService) {
    @Get
    fun search(
        authentication: Authentication,
        @QueryValue(defaultValue = "25") limit: Int,
        @QueryValue @Nullable cursor: String?,
        @QueryValue from: String,
        @QueryValue to: String,
        @QueryValue @Nullable actorIssuer: String?,
        @QueryValue @Nullable actorSubject: String?,
        @QueryValue @Nullable action: String?,
        @QueryValue @Nullable outcome: String?,
        @QueryValue @Nullable correlationId: UUID?,
        @QueryValue @Nullable traceparent: String?,
        @QueryValue @Nullable institutionId: UUID?,
        @QueryValue @Nullable scope: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable requestCorrelation: String?,
        @Header("traceparent") @Nullable requestTraceparent: String?
    ): HttpResponse<*> {
        val context = PlatformContextValidator.validate(requestCorrelation, requestTraceparent)
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context)
        }
        val correlation = context.correlationId!!
        return try {
            HttpResponse.ok(
                service.search(
                    authentication, limit, cursor, from, to, actorIssuer, actorSubject,
                    action, outcome, correlationId, traceparent, institutionId, scope, reason, correlation,
                    requestTraceparent
                )
            )
        } catch (exception: AuthorizationService.AccessDeniedException) {
            if (exception.error() != PlatformError.INVALID_TOKEN &&
                exception.error() != PlatformError.INVALID_REQUEST
            ) {
                service.recordDenied(authentication, reason, correlation, requestTraceparent)
            }
            HttpResponse.status<Any>(exception.error().status())
                .contentType("application/problem+json")
                .body(PlatformProblemDetails.of(exception.error(), correlation))
        } catch (exception: PlatformException) {
            HttpResponse.status<Any>(exception.error().status())
                .contentType("application/problem+json")
                .body(PlatformProblemDetails.of(exception.error(), correlation))
        }
    }
}
