package com.subhrodip.placementportal.admin;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.ErrorDefinition;
import com.subhrodip.placementportal.errors.ProblemDetails;
import com.subhrodip.placementportal.errors.ProblemDetailsFactory;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;
import jakarta.inject.Inject;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Controller("/api/v1/admin")
@Secured(SecurityRule.IS_AUTHENTICATED)
public final class AdminOperationsController {
    private static final ProblemDetailsFactory PROBLEMS = new ProblemDetailsFactory();
    private final AdminAuthorization authorization;
    private final ReplayIdempotencyStore replayStore;
    private final AuditSearchClient auditSearchClient;

    @Inject
    AdminOperationsController(AdminAuthorization authorization, ReplayIdempotencyStore replayStore,
                              AuditSearchClient auditSearchClient) {
        this.authorization = authorization;
        this.replayStore = replayStore;
        this.auditSearchClient = auditSearchClient;
    }

    AdminOperationsController(AdminAuthorization authorization, ReplayIdempotencyStore replayStore) {
        this(authorization, replayStore, AuditSearchClient.empty());
    }

    @Get("/audit")
    public HttpResponse<Map<String, Object>> audit(HttpRequest<?> request, Authentication authentication,
                                                   @QueryValue("from") String from, @QueryValue("to") String to,
                                                   @QueryValue("limit") Integer limit,
                                                   @Nullable @QueryValue("scope") String scope,
                                                   @Nullable @QueryValue("institutionId") UUID institutionId,
                                                   @Nullable @QueryValue("action") String action,
                                                   @Nullable @QueryValue("actor") String actor,
                                                   @Nullable @QueryValue("target") UUID target,
                                                   @Nullable @QueryValue("outcome") String outcome,
                                                   @Nullable @QueryValue("correlation") UUID eventCorrelation,
                                                   @Nullable @QueryValue("cursor") String cursor) {
        return auditInternal(request, authentication, from, to, limit, scope, institutionId, action, actor, target,
                outcome, eventCorrelation, cursor);
    }

    private HttpResponse<Map<String, Object>> auditInternal(HttpRequest<?> request, Authentication authentication,
                                                             String from, String to, Integer limit, String scope,
                                                             UUID institutionId, String action, String actor,
                                                             UUID target, String outcome, UUID eventCorrelation,
                                                             String cursor) {
        String resolvedScope = scope == null || scope.isBlank()
                ? (institutionId == null ? "GLOBAL_PROVIDER" : "INSTITUTION") : scope;
        if (!("GLOBAL_PROVIDER".equals(resolvedScope) || "INSTITUTION".equals(resolvedScope))
                || ("GLOBAL_PROVIDER".equals(resolvedScope) && institutionId != null)
                || ("INSTITUTION".equals(resolvedScope) && institutionId == null)
                || !authorization.canRead(authentication,
                "INSTITUTION".equals(resolvedScope) ? institutionId : null,
                request.getHeaders().get("X-Access-Reason"))) {
            return HttpResponse.status(HttpStatus.FORBIDDEN);
        }
        if (!validWindow(from, to, limit)) {
            return HttpResponse.badRequest();
        }
        try {
            return HttpResponse.ok(auditSearchClient.search(request.getHeaders().get("Authorization"),
                    request.getHeaders().get("X-Access-Reason"), request.getHeaders().get("X-Correlation-Id"),
                    from, to, limit, resolvedScope, institutionId, action, actor, target, outcome, eventCorrelation,
                    cursor));
        } catch (HttpAuditSearchClient.AuditSearchUnavailable unavailable) {
            return HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    HttpResponse<Map<String, Object>> audit(HttpRequest<?> request, Authentication authentication,
                                            String from, String to, Integer limit) {
        return auditInternal(request, authentication, from, to, limit, null, null, null, null, null, null, null, null);
    }

    HttpResponse<Map<String, Object>> audit(HttpRequest<?> request, Authentication authentication,
                                            String from, String to, Integer limit, String scope, UUID institutionId) {
        return auditInternal(request, authentication, from, to, limit, scope, institutionId, null, null, null, null, null, null);
    }

    @Post("/reliability/replay")
    @ExecuteOn(TaskExecutors.BLOCKING)
    public HttpResponse<?> replay(HttpRequest<?> request, Authentication authentication,
                                  @Body Map<String, String> command) {
        String reason = request.getHeaders().get("X-Access-Reason");
        String idempotencyKey = request.getHeaders().get("Idempotency-Key");
        String traceparent = request.getHeaders().get("traceparent");
        String scope = command == null ? null : command.get("scope");
        UUID institutionId = parseUuid(command == null ? null : command.get("institutionId"));
        if (command == null || ("GLOBAL_PROVIDER".equals(scope) && command.containsKey("institutionId"))
                || !authorization.canReplay(authentication, reason, idempotencyKey, scope, institutionId)) {
            return HttpResponse.status(HttpStatus.FORBIDDEN);
        }
        UUID dlqRecordId = parseUuid(command.get("dlqRecordId"));
        if (dlqRecordId == null) {
            return HttpResponse.badRequest();
        }
        String header = request.getHeaders().get("X-Correlation-Id");
        UUID correlationId = header == null ? UUID.randomUUID() : parseUuid(header);
        if (correlationId == null) {
            return HttpResponse.badRequest();
        }
        if (traceparent != null && !traceparent.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")) {
            return HttpResponse.badRequest();
        }
        try {
            ReplayIdempotencyStore.ReplayResult result = replayStore.claim(
                    (String) authentication.getAttributes().get("iss"), authentication.getName(),
                    scope, institutionId, idempotencyKey, dlqRecordId, correlationId, reason, traceparent);
            if ("CONFLICT".equals(result.status())) {
                return problem(ErrorCatalog.IDEMPOTENCY_CONFLICT, correlationId);
            }
            return HttpResponse.status(HttpStatus.ACCEPTED)
                    .body(Map.of("status", result.status(), "commandId", result.commandId().toString(),
                            "correlationId", result.correlationId().toString()));
        } catch (SQLException unavailable) {
            return problem(ErrorCatalog.DEPENDENCY_UNAVAILABLE, correlationId);
        }
    }

    private static HttpResponse<ProblemDetails> problem(ErrorDefinition definition, UUID correlationId) {
        return HttpResponse.status(HttpStatus.valueOf(definition.httpStatus()))
                .contentType("application/problem+json")
                .header("X-Correlation-Id", correlationId.toString())
                .body(PROBLEMS.create(definition, correlationId));
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            UUID uuid = UUID.fromString(value);
            return uuid.toString().equalsIgnoreCase(value) ? uuid : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static boolean validWindow(String from, String to, Integer limit) {
        if (from == null || to == null || limit == null || limit < 1 || limit > 100) {
            return false;
        }
        try {
            Instant start = Instant.parse(from);
            Instant end = Instant.parse(to);
            return !end.isBefore(start) && Duration.between(start, end).compareTo(Duration.ofDays(31)) <= 0;
        } catch (RuntimeException exception) {
            return false;
        }
    }
}
