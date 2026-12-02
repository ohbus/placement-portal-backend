package com.subhrodip.placementportal.admin;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Inject;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Controller("/api/v1/admin")
@Secured(SecurityRule.IS_AUTHENTICATED)
public final class AdminOperationsController {
    private final AdminAuthorization authorization;
    private final ReplayIdempotencyStore replayStore;

    public AdminOperationsController(AdminAuthorization authorization) {
        this(authorization, new ReplayIdempotencyStore());
    }

    @Inject
    AdminOperationsController(AdminAuthorization authorization, ReplayIdempotencyStore replayStore) {
        this.authorization = authorization;
        this.replayStore = replayStore;
    }

    @Get("/audit")
    public HttpResponse<Map<String, Object>> audit(HttpRequest<?> request, Authentication authentication,
                                                   @QueryValue("from") String from, @QueryValue("to") String to,
                                                   @QueryValue("limit") Integer limit,
                                                   @Nullable @QueryValue("scope") String scope,
                                                   @Nullable @QueryValue("institutionId") UUID institutionId) {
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
        return HttpResponse.ok(Map.of("scope", resolvedScope, "items", List.of(), "nextCursor", ""));
    }

    HttpResponse<Map<String, Object>> audit(HttpRequest<?> request, Authentication authentication,
                                            String from, String to, Integer limit) {
        return audit(request, authentication, from, to, limit, null, null);
    }

    @Post("/reliability/replay")
    public HttpResponse<Map<String, String>> replay(HttpRequest<?> request, Authentication authentication,
                                                     @Body Map<String, String> command) {
        String reason = request.getHeaders().get("X-Access-Reason");
        String idempotencyKey = request.getHeaders().get("Idempotency-Key");
        String scope = command == null ? null : command.get("scope");
        UUID institutionId = parseUuid(command == null ? null : command.get("institutionId"));
        if (command == null || !validScope(scope, institutionId)
                || !authorization.canReplay(authentication, reason, idempotencyKey, scope, institutionId)) {
            return HttpResponse.status(HttpStatus.FORBIDDEN);
        }
        UUID dlqRecordId = parseUuid(command.get("dlqRecordId"));
        if (dlqRecordId == null) {
            return HttpResponse.badRequest();
        }
        UUID correlationId = parseUuid(request.getHeaders().get("X-Correlation-Id"));
        if (request.getHeaders().get("X-Correlation-Id") != null && correlationId == null) {
            return HttpResponse.badRequest();
        }
        ReplayIdempotencyStore.ReplayResult result = replayStore.claim(
                authentication.getName(), scope, institutionId, idempotencyKey, dlqRecordId, correlationId);
        if ("CONFLICT".equals(result.status())) {
            return HttpResponse.status(HttpStatus.CONFLICT);
        }
        return HttpResponse.status(HttpStatus.ACCEPTED)
                .body(Map.of("status", result.status(), "commandId", result.commandId().toString(),
                        "correlationId", result.correlationId().toString()));
    }

    private static boolean validScope(String scope, UUID institutionId) {
        return ("GLOBAL_PROVIDER".equals(scope) && institutionId == null)
                || ("INSTITUTION".equals(scope) && institutionId != null);
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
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
