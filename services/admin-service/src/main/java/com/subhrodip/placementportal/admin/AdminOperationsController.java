package com.subhrodip.placementportal.admin;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@Controller("/api/v1/admin")
@Secured(SecurityRule.IS_AUTHENTICATED)
public final class AdminOperationsController {
    private final AdminAuthorization authorization;

    public AdminOperationsController(AdminAuthorization authorization) {
        this.authorization = authorization;
    }

    @Get("/audit")
    public HttpResponse<Map<String, Object>> audit(HttpRequest<?> request, Authentication authentication,
                                                   @QueryValue("from") String from, @QueryValue("to") String to,
                                                   @QueryValue("limit") Integer limit) {
        if (!authorization.canRead(authentication, null, request.getHeaders().get("X-Access-Reason"))) {
            return HttpResponse.status(HttpStatus.FORBIDDEN);
        }
        if (!validWindow(from, to, limit)) {
            return HttpResponse.badRequest();
        }
        return HttpResponse.ok(Map.of("scope", "GLOBAL_PROVIDER", "items", List.of(), "nextCursor", ""));
    }

    @Post("/reliability/replay")
    public HttpResponse<Map<String, String>> replay(HttpRequest<?> request, Authentication authentication,
                                                     @Body Map<String, String> command) {
        String reason = request.getHeaders().get("X-Access-Reason");
        String idempotencyKey = request.getHeaders().get("Idempotency-Key");
        if (!authorization.canReplay(authentication, reason, idempotencyKey)) {
            return HttpResponse.status(HttpStatus.FORBIDDEN);
        }
        if (command == null || command.get("eventId") == null || command.get("eventId").isBlank()) {
            return HttpResponse.badRequest();
        }
        return HttpResponse.status(HttpStatus.ACCEPTED)
                .body(Map.of("status", "ACCEPTED", "eventId", command.get("eventId")));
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
