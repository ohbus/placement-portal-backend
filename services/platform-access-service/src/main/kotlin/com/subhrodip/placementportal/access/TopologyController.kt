package com.subhrodip.placementportal.access

import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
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
import java.util.UUID

@Controller("/api/v1/topology")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
class TopologyController(private val service: TopologyService) {
    @Get("/campuses")
    fun listCampuses(
        authentication: Authentication,
        @QueryValue institutionId: UUID,
        @QueryValue(defaultValue = "25") limit: Int,
        @QueryValue @Nullable cursor: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") correlationId: String?,
        @Header("traceparent") @Nullable traceparent: String?
    ): HttpResponse<*> {
        val context = PlatformContextValidator.validate(correlationId, traceparent)
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context)
        }
        val requestCorrelation = context.correlationId!!
        return safe(authentication, "topology.campus.list", institutionId, reason, traceparent, requestCorrelation, {
            service.listCampuses(authentication, institutionId, limit, cursor, reason, requestCorrelation, traceparent)
        })
    }

    @Post("/campuses")
    fun createCampus(
        authentication: Authentication,
        @Body command: CampusCommand?,
        @Header("Idempotency-Key") idempotencyKey: String?,
        @Header("X-Correlation-Id") correlationId: String?,
        @Header("traceparent") traceparent: String?
    ): HttpResponse<*> {
        val context = PlatformContextValidator.validate(correlationId, traceparent)
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context)
        }
        val requestCorrelation = context.correlationId!!
        if (command == null || !TopologyCommandBoundary.hasRecentMfa(command.mfaAssurance)) {
            return TopologyCommandBoundary.invalidMfa(requestCorrelation)
        }
        return safe(
            authentication,
            "topology.campus.create",
            command.institutionId,
            command.reason,
            traceparent,
            requestCorrelation,
            { service.createCampus(authentication, command, idempotencyKey, requestCorrelation, traceparent) },
            { value -> HttpResponse.created((value as TopologyService.CreateCampusResult).campus()) }
        )
    }

    @Get("/departments")
    fun listDepartments(
        authentication: Authentication,
        @QueryValue institutionId: UUID,
        @QueryValue(defaultValue = "25") limit: Int,
        @QueryValue @Nullable cursor: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") correlationId: String?,
        @Header("traceparent") @Nullable traceparent: String?
    ): HttpResponse<*> {
        val context = PlatformContextValidator.validate(correlationId, traceparent)
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context)
        }
        val requestCorrelation = context.correlationId!!
        return safe(authentication, "topology.department.list", institutionId, reason, traceparent, requestCorrelation, {
            service.listDepartments(authentication, institutionId, limit, cursor, reason, requestCorrelation, traceparent)
        })
    }

    @Post("/departments")
    fun createDepartment(
        authentication: Authentication,
        @Body command: DepartmentCommand?,
        @Header("Idempotency-Key") idempotencyKey: String?,
        @Header("X-Correlation-Id") correlationId: String?,
        @Header("traceparent") traceparent: String?
    ): HttpResponse<*> {
        val context = PlatformContextValidator.validate(correlationId, traceparent)
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context)
        }
        val requestCorrelation = context.correlationId!!
        if (command == null || !TopologyCommandBoundary.hasRecentMfa(command.mfaAssurance)) {
            return TopologyCommandBoundary.invalidMfa(requestCorrelation)
        }
        return safe(
            authentication,
            "topology.department.create",
            command.institutionId,
            command.reason,
            traceparent,
            requestCorrelation,
            { service.createDepartment(authentication, command, idempotencyKey, requestCorrelation, traceparent) },
            { value -> HttpResponse.created((value as TopologyService.CreateDepartmentResult).department()) }
        )
    }

    @Get("/relationships")
    fun listRelationships(
        authentication: Authentication,
        @QueryValue institutionId: UUID,
        @QueryValue(defaultValue = "25") limit: Int,
        @QueryValue @Nullable cursor: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") correlationId: String?,
        @Header("traceparent") @Nullable traceparent: String?
    ): HttpResponse<*> {
        val context = PlatformContextValidator.validate(correlationId, traceparent)
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context)
        }
        val requestCorrelation = context.correlationId!!
        return safe(
            authentication,
            "topology.relationship.list",
            institutionId,
            reason,
            traceparent,
            requestCorrelation,
            {
                service.listRelationships(
                    authentication,
                    institutionId,
                    limit,
                    cursor,
                    reason,
                    requestCorrelation,
                    traceparent
                )
            }
        )
    }

    @Post("/relationships")
    fun createRelationship(
        authentication: Authentication,
        @Body command: RelationshipCommand?,
        @Header("Idempotency-Key") idempotencyKey: String?,
        @Header("X-Correlation-Id") correlationId: String?,
        @Header("traceparent") traceparent: String?
    ): HttpResponse<*> {
        val context = PlatformContextValidator.validate(correlationId, traceparent)
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context)
        }
        val requestCorrelation = context.correlationId!!
        if (command == null || !TopologyCommandBoundary.hasRecentMfa(command.mfaAssurance)) {
            return TopologyCommandBoundary.invalidMfa(requestCorrelation)
        }
        return safe(
            authentication,
            "topology.relationship.create",
            command.institutionId,
            command.reason,
            traceparent,
            requestCorrelation,
            { service.createRelationship(authentication, command, idempotencyKey, requestCorrelation, traceparent) },
            { value -> HttpResponse.created((value as TopologyService.CreateRelationshipResult).relationship()) }
        )
    }

    private fun safe(
        authentication: Authentication,
        action: String,
        institutionId: UUID?,
        reason: String?,
        traceparent: String?,
        correlationId: UUID,
        work: () -> Any,
        success: (Any) -> HttpResponse<*> = { HttpResponse.ok(it) }
    ): HttpResponse<*> {
        return try {
            success(work())
        } catch (exception: AuthorizationService.AccessDeniedException) {
            if (exception.error() != PlatformError.INVALID_TOKEN &&
                exception.error() != PlatformError.INVALID_REQUEST
            ) {
                service.recordDenied(authentication, action, institutionId, reason, correlationId, traceparent)
            }
            HttpResponse.status<Any>(exception.error().status())
                .contentType("application/problem+json")
                .body(PlatformProblemDetails.of(exception.error(), correlationId))
        } catch (exception: PlatformException) {
            HttpResponse.status<Any>(exception.error().status())
                .contentType("application/problem+json")
                .body(PlatformProblemDetails.of(exception.error(), correlationId))
        }
    }
}
