package com.subhrodip.placementportal.gateway

import com.subhrodip.placementportal.errors.ErrorCatalog
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpRequest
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
import io.micronaut.security.rules.SecurityRule
import java.util.UUID

@Controller("/api/v1/topology")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
class TopologyGatewayController(private val platformAccessClient: PlatformAccessClient) {
    @Get("/institutions")
    fun listInstitutions(
        request: HttpRequest<*>,
        @QueryValue("limit") @Nullable limit: Int?,
        @QueryValue("cursor") @Nullable cursor: String?
    ): HttpResponse<*> {
        val validation = invalidLimit(request, limit)
        if (validation != null) {
            return validation
        }
        return platformAccessClient.listInstitutions(
            request.headers["Authorization"],
            request.headers["X-Correlation-Id"].orEmpty(),
            request.headers["traceparent"].orEmpty(),
            request.headers["X-Access-Reason"],
            limit,
            cursor
        )
    }

    @Post("/institutions")
    fun createInstitution(
        request: HttpRequest<*>,
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body command: InstitutionCommand?
    ): HttpResponse<*> {
        if (command == null) {
            return malformedRequest(request)
        }
        val resolvedReason = command.reason ?: request.headers["X-Access-Reason"]
        return platformAccessClient.createInstitution(
            request.headers["Authorization"],
            idempotencyKey,
            request.headers["X-Correlation-Id"].orEmpty(),
            request.headers["traceparent"].orEmpty(),
            resolvedReason,
            command.copy(reason = resolvedReason)
        )
    }

    @Get("/campuses")
    fun listCampuses(
        request: HttpRequest<*>,
        @QueryValue @Nullable institutionId: UUID?,
        @QueryValue @Nullable limit: Int?,
        @QueryValue @Nullable cursor: String?
    ): HttpResponse<*> {
        val validation = invalidTenantCollection(request, institutionId, limit)
        if (validation != null) {
            return validation
        }
        return platformAccessClient.listCampuses(
            request.headers["Authorization"],
            request.headers["X-Correlation-Id"].orEmpty(),
            request.headers["traceparent"].orEmpty(),
            request.headers["X-Access-Reason"],
            institutionId!!,
            limit,
            cursor
        )
    }

    @Post("/campuses")
    fun createCampus(
        request: HttpRequest<*>,
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body command: CampusCommand?
    ): HttpResponse<*> {
        if (command == null) {
            return malformedRequest(request)
        }
        return platformAccessClient.createCampus(
            request.headers["Authorization"],
            idempotencyKey,
            request.headers["X-Correlation-Id"].orEmpty(),
            request.headers["traceparent"].orEmpty(),
            command.copy(reason = command.reason ?: request.headers["X-Access-Reason"])
        )
    }

    @Get("/departments")
    fun listDepartments(
        request: HttpRequest<*>,
        @QueryValue @Nullable institutionId: UUID?,
        @QueryValue @Nullable limit: Int?,
        @QueryValue @Nullable cursor: String?
    ): HttpResponse<*> {
        val validation = invalidTenantCollection(request, institutionId, limit)
        if (validation != null) {
            return validation
        }
        return platformAccessClient.listDepartments(
            request.headers["Authorization"],
            request.headers["X-Correlation-Id"].orEmpty(),
            request.headers["traceparent"].orEmpty(),
            request.headers["X-Access-Reason"],
            institutionId!!,
            limit,
            cursor
        )
    }

    @Post("/departments")
    fun createDepartment(
        request: HttpRequest<*>,
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body command: DepartmentCommand?
    ): HttpResponse<*> {
        if (command == null) {
            return malformedRequest(request)
        }
        return platformAccessClient.createDepartment(
            request.headers["Authorization"],
            idempotencyKey,
            request.headers["X-Correlation-Id"].orEmpty(),
            request.headers["traceparent"].orEmpty(),
            command.copy(reason = command.reason ?: request.headers["X-Access-Reason"])
        )
    }

    @Get("/relationships")
    fun listRelationships(
        request: HttpRequest<*>,
        @QueryValue @Nullable institutionId: UUID?,
        @QueryValue @Nullable limit: Int?,
        @QueryValue @Nullable cursor: String?
    ): HttpResponse<*> {
        val validation = invalidTenantCollection(request, institutionId, limit)
        if (validation != null) {
            return validation
        }
        return platformAccessClient.listRelationships(
            request.headers["Authorization"],
            request.headers["X-Correlation-Id"].orEmpty(),
            request.headers["traceparent"].orEmpty(),
            request.headers["X-Access-Reason"],
            institutionId!!,
            limit,
            cursor
        )
    }

    @Post("/relationships")
    fun createRelationship(
        request: HttpRequest<*>,
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body command: RelationshipCommand?
    ): HttpResponse<*> {
        if (command == null) {
            return malformedRequest(request)
        }
        return platformAccessClient.createRelationship(
            request.headers["Authorization"],
            idempotencyKey,
            request.headers["X-Correlation-Id"].orEmpty(),
            request.headers["traceparent"].orEmpty(),
            command.copy(reason = command.reason ?: request.headers["X-Access-Reason"])
        )
    }

    companion object {
        private fun invalidTenantCollection(
            request: HttpRequest<*>,
            institutionId: UUID?,
            limit: Int?
        ): HttpResponse<*>? {
            if (institutionId == null) {
                return ProblemResponses.of(
                    ErrorCatalog.TENANT_CONTEXT_REQUIRED,
                    request.headers["X-Correlation-Id"]
                )
            }
            return invalidLimit(request, limit)
        }

        private fun invalidLimit(request: HttpRequest<*>, limit: Int?): HttpResponse<*>? {
            if (limit != null && (limit < 1 || limit > 100)) {
                return ProblemResponses.of(
                    ErrorCatalog.PAGINATION_INVALID,
                    request.headers["X-Correlation-Id"]
                )
            }
            return null
        }

        private fun malformedRequest(request: HttpRequest<*>): HttpResponse<*> =
            ProblemResponses.of(ErrorCatalog.MALFORMED_REQUEST, request.headers["X-Correlation-Id"])
    }
}
