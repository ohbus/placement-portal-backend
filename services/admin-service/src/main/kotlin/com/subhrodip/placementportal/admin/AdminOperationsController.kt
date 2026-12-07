package com.subhrodip.placementportal.admin

import com.subhrodip.placementportal.errors.ErrorCatalog
import com.subhrodip.placementportal.errors.ErrorDefinition
import com.subhrodip.placementportal.errors.ProblemDetails
import com.subhrodip.placementportal.errors.ProblemDetailsFactory
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.QueryValue
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import jakarta.inject.Inject
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Controller("/api/v1/admin")
@Secured(SecurityRule.IS_AUTHENTICATED)
class AdminOperationsController @Inject constructor(
    private val authorization: AdminAuthorization,
    private val replayStore: ReplayIdempotencyStore?,
    private val auditSearchClient: AuditSearchClient
) {
    internal constructor(authorization: AdminAuthorization, replayStore: ReplayIdempotencyStore?) : this(authorization, replayStore, AuditSearchClient.empty())

    @Get("/audit")
    @ExecuteOn(TaskExecutors.BLOCKING)
    fun audit(request: HttpRequest<*>, authentication: Authentication?, @QueryValue("from") from: String, @QueryValue("to") to: String, @QueryValue("limit") limit: Int?, @Nullable @QueryValue("scope") scope: String?, @Nullable @QueryValue("institutionId") institutionId: UUID?, @Nullable @QueryValue("action") action: String?, @Nullable @QueryValue("actor") actor: String?, @Nullable @QueryValue("target") target: UUID?, @Nullable @QueryValue("outcome") outcome: String?, @Nullable @QueryValue("correlation") eventCorrelation: UUID?, @Nullable @QueryValue("cursor") cursor: String?): HttpResponse<Map<String, Any?>> = auditInternal(request, authentication, from, to, limit, scope, institutionId, action, actor, target, outcome, eventCorrelation, cursor)

    private fun auditInternal(request: HttpRequest<*>, authentication: Authentication?, from: String, to: String, limit: Int?, scope: String?, institutionId: UUID?, action: String?, actor: String?, target: UUID?, outcome: String?, eventCorrelation: UUID?, cursor: String?): HttpResponse<Map<String, Any?>> {
        val reason = request.headers["X-Access-Reason"]
        val correlationHeader = request.headers["X-Correlation-Id"]
        val resolvedScope = if (scope.isNullOrBlank()) if (institutionId == null) "GLOBAL_PROVIDER" else "INSTITUTION" else scope
        if (reason.isNullOrBlank() || reason.length > 500 || resolvedScope !in listOf("GLOBAL_PROVIDER", "INSTITUTION") || (resolvedScope == "GLOBAL_PROVIDER" && institutionId != null) || (resolvedScope == "INSTITUTION" && institutionId == null) || !authorization.canRead(authentication, if (resolvedScope == "INSTITUTION") institutionId else null, reason)) return HttpResponse.status(HttpStatus.FORBIDDEN)
        if (!validWindow(from, to, limit) || (correlationHeader != null && parseUuid(correlationHeader) == null)) return HttpResponse.badRequest()
        return try { HttpResponse.ok(auditSearchClient.search(request.headers["Authorization"], reason, correlationHeader, from, to, limit!!, resolvedScope, institutionId, action, actor, target, outcome, eventCorrelation, cursor)) } catch (_: HttpAuditSearchClient.AuditSearchUnavailable) { HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE) }
    }

    internal fun audit(request: HttpRequest<*>, authentication: Authentication?, from: String, to: String, limit: Int?) = auditInternal(request, authentication, from, to, limit, null, null, null, null, null, null, null, null)
    internal fun audit(request: HttpRequest<*>, authentication: Authentication?, from: String, to: String, limit: Int?, scope: String, institutionId: UUID?) = auditInternal(request, authentication, from, to, limit, scope, institutionId, null, null, null, null, null, null)

    @Post("/reliability/replay")
    @ExecuteOn(TaskExecutors.BLOCKING)
    fun replay(request: HttpRequest<*>, authentication: Authentication?, @Body command: Map<String, String>?): HttpResponse<*> {
        val reason = request.headers["X-Access-Reason"]; val idempotencyKey = request.headers["Idempotency-Key"]; val traceparent = request.headers["traceparent"]
        val scope = command?.get("scope"); val institutionId = parseUuid(command?.get("institutionId"))
        if (command == null || (scope == "GLOBAL_PROVIDER" && command.containsKey("institutionId")) || !authorization.canReplay(authentication, reason, idempotencyKey, scope, institutionId)) return HttpResponse.status<Any>(HttpStatus.FORBIDDEN)
        val dlqRecordId = parseUuid(command["dlqRecordId"]) ?: return HttpResponse.badRequest<Any>()
        val header = request.headers["X-Correlation-Id"]; val correlationId = if (header == null) UUID.randomUUID() else parseUuid(header) ?: return HttpResponse.badRequest<Any>()
        if (traceparent != null && !Regex("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}").matches(traceparent)) return HttpResponse.badRequest<Any>()
        val store = replayStore ?: return problem(ErrorCatalog.DEPENDENCY_UNAVAILABLE, correlationId)
        return try {
            val result = store.claim(authentication?.attributes?.get("iss") as? String, authentication?.name, scope, institutionId, idempotencyKey, dlqRecordId, correlationId, reason, traceparent)
            if (result.status == "CONFLICT") problem(ErrorCatalog.IDEMPOTENCY_CONFLICT, correlationId) else HttpResponse.accepted<Any>().body(mapOf("status" to result.status, "commandId" to result.commandId.toString(), "correlationId" to result.correlationId.toString()))
        } catch (_: SQLException) { problem(ErrorCatalog.DEPENDENCY_UNAVAILABLE, correlationId) }
    }

    companion object {
        private val problems = ProblemDetailsFactory()
        private fun problem(definition: ErrorDefinition, correlationId: UUID): HttpResponse<ProblemDetails> = HttpResponse.status<ProblemDetails>(HttpStatus.valueOf(definition.httpStatus())).contentType("application/problem+json").header("X-Correlation-Id", correlationId.toString()).body(problems.create(definition, correlationId))
        private fun parseUuid(value: String?): UUID? = if (value.isNullOrBlank()) null else try { UUID.fromString(value).takeIf { it.toString().equals(value, true) } } catch (_: IllegalArgumentException) { null }
        private fun validWindow(from: String?, to: String?, limit: Int?): Boolean = if (from == null || to == null || limit == null || limit !in 1..100) false else try { val start = Instant.parse(from); val end = Instant.parse(to); !end.isBefore(start) && Duration.between(start, end) <= Duration.ofDays(31) } catch (_: RuntimeException) { false }
    }
}
