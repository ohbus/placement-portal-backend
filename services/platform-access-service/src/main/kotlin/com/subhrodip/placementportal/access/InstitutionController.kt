package com.subhrodip.placementportal.access

import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.QueryValue
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule

@Controller("/api/v1/topology")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
class InstitutionController(private val institutionService: InstitutionService) {
    @Get("/institutions")
    fun list(
        authentication: Authentication,
        @Header("X-Correlation-Id") correlationId: String?,
        @Header("traceparent") traceparent: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @QueryValue("limit") @Nullable limit: Int?,
        @QueryValue("cursor") @Nullable cursor: String?
    ): HttpResponse<*> {
        val context = PlatformContextValidator.validate(correlationId, traceparent)
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context)
        }
        val requestCorrelation = context.correlationId!!
        return try {
            HttpResponse.ok(
                institutionService.list(
                    authentication,
                    limit ?: 25,
                    cursor,
                    reason,
                    requestCorrelation,
                    traceparent
                )
            )
        } catch (e: AuthorizationService.AccessDeniedException) {
            if (e.error() != PlatformError.INVALID_REQUEST && e.error() != PlatformError.INVALID_TOKEN) {
                institutionService.recordDenied(
                    authentication,
                    "topology.institution.list",
                    reason,
                    requestCorrelation,
                    traceparent
                )
            }
            HttpResponse.status<Any>(e.error().status())
                .contentType("application/problem+json")
                .body(PlatformProblemDetails.of(e.error(), requestCorrelation))
        } catch (e: InstitutionService.InvalidRequestException) {
            HttpResponse.status<Any>(e.error().status())
                .contentType("application/problem+json")
                .body(PlatformProblemDetails.of(e.error(), requestCorrelation))
        }
    }

    @Post("/institutions")
    fun create(
        authentication: Authentication,
        @Header("Idempotency-Key") idempotencyKey: String?,
        @Header("X-Correlation-Id") correlationId: String?,
        @Header("traceparent") traceparent: String?,
        @Body command: InstitutionCommand?
    ): HttpResponse<*> {
        val context = PlatformContextValidator.validate(correlationId, traceparent)
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context)
        }
        val requestCorrelation = context.correlationId!!
        if (command == null || !TopologyCommandBoundary.hasRecentMfa(command.mfaAssurance)) {
            return TopologyCommandBoundary.invalidMfa(requestCorrelation)
        }
        return try {
            val result = institutionService.create(
                authentication,
                command,
                idempotencyKey,
                requestCorrelation,
                requestCorrelation,
                traceparent
            )
            HttpResponse.created(result.institution())
        } catch (e: AuthorizationService.AccessDeniedException) {
            if (e.error() != PlatformError.INVALID_REQUEST && e.error() != PlatformError.INVALID_TOKEN) {
                institutionService.recordDenied(
                    authentication,
                    "topology.institution.create",
                    command.reason,
                    requestCorrelation,
                    traceparent
                )
            }
            HttpResponse.status<Any>(e.error().status())
                .contentType("application/problem+json")
                .body(PlatformProblemDetails.of(e.error(), requestCorrelation))
        } catch (e: InstitutionService.ConflictException) {
            HttpResponse.status<Any>(HttpStatus.CONFLICT)
                .contentType("application/problem+json")
                .body(PlatformProblemDetails.of(e.error(), requestCorrelation))
        } catch (e: InstitutionService.InvalidRequestException) {
            HttpResponse.status<Any>(e.error().status())
                .contentType("application/problem+json")
                .body(PlatformProblemDetails.of(e.error(), requestCorrelation))
        }
    }
}
