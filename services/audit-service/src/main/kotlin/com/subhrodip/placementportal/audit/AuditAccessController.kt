package com.subhrodip.placementportal.audit

import io.micronaut.context.annotation.Value
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.QueryValue
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import jakarta.inject.Inject
import java.time.Instant
import java.util.UUID

@Controller("/api/v1/audit")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
class AuditAccessController @Inject constructor(
    private val service: AuditIngestionService,
    @Value("\${placementportal.security.mfa-assurance-source:}") private val mfaAssuranceSource: String? = "",
) {
    @Get("/events")
    fun search(
        @QueryValue("action") @Nullable action: String?,
        @QueryValue("actor") @Nullable actorHash: String?,
        @QueryValue("target") @Nullable targetId: UUID?,
        @QueryValue("outcome") @Nullable outcome: String?,
        @QueryValue("from") @Nullable from: Instant?,
        @QueryValue("to") @Nullable to: Instant?,
        @QueryValue("limit") @Nullable limit: Int?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        authentication: Authentication?,
    ): HttpResponse<*> {
        val institutionId = AuditAccessAuthorization.institution(authentication)
        if (institutionId == null || !AuditAccessAuthorization.canRead(authentication, reason)) {
            return HttpResponse.status<Any>(HttpStatus.FORBIDDEN)
        }
        val boundedLimit = limit ?: 50
        if (boundedLimit !in 1..100) {
            return HttpResponse.badRequest(
                mapOf("code" to "INVALID_AUDIT_LIMIT", "message" to "limit must be between 1 and 100"),
            )
        }
        return try {
            HttpResponse.ok(service.search(institutionId, actorHash, targetId, action, outcome, from, to, boundedLimit))
        } catch (_: IllegalArgumentException) {
            HttpResponse.badRequest(
                mapOf("code" to "INVALID_AUDIT_SEARCH", "message" to "audit search is invalid"),
            )
        } catch (_: AuditIngestionService.AuditIngestionException) {
            HttpResponse.status<Any>(HttpStatus.SERVICE_UNAVAILABLE)
        }
    }

    @Get("/admin/events")
    fun adminSearch(
        @QueryValue("scope") @Nullable scope: String?,
        @QueryValue("institutionId") @Nullable institutionId: UUID?,
        @QueryValue("action") @Nullable action: String?,
        @QueryValue("actor") @Nullable actorHash: String?,
        @QueryValue("target") @Nullable targetId: UUID?,
        @QueryValue("outcome") @Nullable outcome: String?,
        @QueryValue("from") @Nullable from: Instant?,
        @QueryValue("to") @Nullable to: Instant?,
        @QueryValue("limit") @Nullable limit: Int?,
        @QueryValue("correlation") @Nullable correlationId: UUID?,
        @QueryValue("cursor") @Nullable cursor: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        authentication: Authentication?,
    ): HttpResponse<*> = adminSearchFiltered(
        scope,
        institutionId,
        action,
        actorHash,
        targetId,
        outcome,
        from,
        to,
        limit,
        correlationId,
        cursor,
        reason,
        authentication,
    )

    fun adminSearchFiltered(
        scope: String?,
        institutionId: UUID?,
        action: String?,
        actorHash: String?,
        targetId: UUID?,
        outcome: String?,
        from: Instant?,
        to: Instant?,
        limit: Int?,
        correlationId: UUID?,
        cursor: String?,
        reason: String?,
        authentication: Authentication?,
    ): HttpResponse<*> {
        val resolvedScope = if (scope.isNullOrBlank()) {
            if (institutionId == null) "GLOBAL_PROVIDER" else "INSTITUTION"
        } else {
            scope
        }
        if ((resolvedScope != "GLOBAL_PROVIDER" && resolvedScope != "INSTITUTION") ||
            ("GLOBAL_PROVIDER" == resolvedScope && institutionId != null) ||
            ("INSTITUTION" == resolvedScope && institutionId == null) ||
            !AuditAdminAuthorization.canRead(authentication, resolvedScope, institutionId, reason, mfaAssuranceSource)
        ) {
            return HttpResponse.status<Any>(HttpStatus.FORBIDDEN)
        }
        val boundedLimit = limit ?: 50
        if (boundedLimit !in 1..100) {
            return HttpResponse.badRequest(
                mapOf("code" to "INVALID_AUDIT_LIMIT", "message" to "limit must be between 1 and 100"),
            )
        }
        return try {
            val queryInstitution = if ("INSTITUTION" == resolvedScope) institutionId else null
            val events = if (correlationId == null && cursor.isNullOrBlank()) {
                if ("INSTITUTION" == resolvedScope) {
                    service.search(queryInstitution, actorHash, targetId, action, outcome, from, to, boundedLimit)
                } else {
                    service.searchGlobal(actorHash, targetId, action, outcome, from, to, boundedLimit)
                }
            } else {
                if ("INSTITUTION" == resolvedScope) {
                    service.search(
                        queryInstitution,
                        actorHash,
                        targetId,
                        action,
                        outcome,
                        from,
                        to,
                        correlationId,
                        cursor,
                        boundedLimit,
                    )
                } else {
                    service.searchGlobal(
                        actorHash,
                        targetId,
                        action,
                        outcome,
                        from,
                        to,
                        correlationId,
                        cursor,
                        boundedLimit,
                    )
                }
            }
            val response = linkedMapOf<String, Any>("scope" to resolvedScope)
            if (queryInstitution != null) response["institutionId"] = queryInstitution
            response["items"] = events
            response["nextCursor"] = if (events.size == boundedLimit && events.isNotEmpty()) {
                AuditIngestionService.cursor(events.last())
            } else {
                ""
            }
            HttpResponse.ok(response)
        } catch (_: IllegalArgumentException) {
            HttpResponse.badRequest(
                mapOf("code" to "INVALID_AUDIT_SEARCH", "message" to "audit search is invalid"),
            )
        } catch (_: AuditIngestionService.AuditIngestionException) {
            HttpResponse.status<Any>(HttpStatus.SERVICE_UNAVAILABLE)
        }
    }

    @Get("/events/export")
    fun export(
        @QueryValue("action") @Nullable action: String?,
        @QueryValue("actor") @Nullable actorHash: String?,
        @QueryValue("target") @Nullable targetId: UUID?,
        @QueryValue("outcome") @Nullable outcome: String?,
        @QueryValue("from") @Nullable from: Instant?,
        @QueryValue("to") @Nullable to: Instant?,
        @QueryValue("limit") @Nullable limit: Int?,
        @QueryValue("format") @Nullable format: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        authentication: Authentication?,
    ): HttpResponse<*> {
        val institutionId = AuditAccessAuthorization.institution(authentication)
        if (institutionId == null || !AuditAccessAuthorization.canRead(authentication, reason)) {
            return HttpResponse.status<Any>(HttpStatus.FORBIDDEN)
        }
        if (format != null && !"csv".equals(format, ignoreCase = true)) {
            return HttpResponse.badRequest(
                mapOf("code" to "INVALID_AUDIT_EXPORT_FORMAT", "message" to "only csv export is supported"),
            )
        }
        val boundedLimit = limit ?: 100
        if (boundedLimit !in 1..100) {
            return HttpResponse.badRequest(
                mapOf("code" to "INVALID_AUDIT_LIMIT", "message" to "limit must be between 1 and 100"),
            )
        }
        return try {
            val csv = StringBuilder(
                "event_id,actor_hash,institution_id,action,target_id,outcome,occurred_at,correlation_id,retention_class\n",
            )
            for (event in service.search(institutionId, actorHash, targetId, action, outcome, from, to, boundedLimit)) {
                csv.append(csv(event.eventId)).append(',').append(csv(event.actorId)).append(',')
                    .append(csv(event.institutionId)).append(',').append(csv(event.action)).append(',')
                    .append(csv(event.targetId)).append(',').append(csv(event.outcome)).append(',')
                    .append(csv(event.occurredAt)).append(',').append(csv(event.correlationId)).append(',')
                    .append(csv(event.retentionClass)).append('\n')
            }
            HttpResponse.ok(csv.toString()).contentType(MediaType.TEXT_CSV_TYPE)
        } catch (_: IllegalArgumentException) {
            HttpResponse.badRequest(
                mapOf("code" to "INVALID_AUDIT_SEARCH", "message" to "audit search is invalid"),
            )
        } catch (_: AuditIngestionService.AuditIngestionException) {
            HttpResponse.status<Any>(HttpStatus.SERVICE_UNAVAILABLE)
        }
    }

    private companion object {
        private fun csv(value: Any?): String {
            val text = value?.toString().orEmpty()
            return "\"${text.replace("\"", "\"\"")}\""
        }
    }
}
