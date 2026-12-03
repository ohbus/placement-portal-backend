package com.subhrodip.placementportal.audit;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import java.util.List;
import java.util.LinkedHashMap;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Controller("/api/v1/audit")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
public final class AuditAccessController {
    private final AuditIngestionService service;

    public AuditAccessController(AuditIngestionService service) {
        this.service = service;
    }

    @Get("/events")
    public HttpResponse<?> search(@QueryValue("action") @Nullable String action,
                                  @QueryValue("actor") @Nullable String actorHash,
                                  @QueryValue("target") @Nullable UUID targetId,
                                  @QueryValue("outcome") @Nullable String outcome,
                                  @QueryValue("from") @Nullable Instant from,
                                  @QueryValue("to") @Nullable Instant to,
                                  @QueryValue("limit") @Nullable Integer limit,
                                  @Header("X-Access-Reason") @Nullable String reason,
                                  Authentication authentication) {
        UUID institutionId = AuditAccessAuthorization.institution(authentication);
        if (institutionId == null || !AuditAccessAuthorization.canRead(authentication, reason)) {
            return HttpResponse.status(HttpStatus.FORBIDDEN);
        }
        int boundedLimit = limit == null ? 50 : limit;
        if (boundedLimit < 1 || boundedLimit > 100) {
            return HttpResponse.badRequest(Map.of("code", "INVALID_AUDIT_LIMIT",
                    "message", "limit must be between 1 and 100"));
        }
        try {
            return HttpResponse.ok(service.search(institutionId, actorHash, targetId, action, outcome, from, to,
                    boundedLimit));
        } catch (IllegalArgumentException invalidSearch) {
            return HttpResponse.badRequest(Map.of("code", "INVALID_AUDIT_SEARCH",
                    "message", "audit search is invalid"));
        } catch (AuditIngestionService.AuditIngestionException unavailable) {
            return HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    @Get("/admin/events")
    public HttpResponse<?> adminSearch(@QueryValue("scope") @Nullable String scope,
                                       @QueryValue("institutionId") @Nullable UUID institutionId,
                                       @QueryValue("action") @Nullable String action,
                                       @QueryValue("actor") @Nullable String actorHash,
                                       @QueryValue("target") @Nullable UUID targetId,
                                       @QueryValue("outcome") @Nullable String outcome,
                                       @QueryValue("from") @Nullable Instant from,
                                       @QueryValue("to") @Nullable Instant to,
                                       @QueryValue("limit") @Nullable Integer limit,
                                       @QueryValue("correlation") @Nullable UUID correlationId,
                                       @QueryValue("cursor") @Nullable String cursor,
                                       @Header("X-Access-Reason") @Nullable String reason,
                                       Authentication authentication) {
        return adminSearchFiltered(scope, institutionId, action, actorHash, targetId, outcome, from, to, limit,
                correlationId, cursor, reason, authentication);
    }

    public HttpResponse<?> adminSearchFiltered(String scope, UUID institutionId, String action, String actorHash,
                                               UUID targetId, String outcome, Instant from, Instant to, Integer limit,
                                               UUID correlationId, String cursor, String reason,
                                               Authentication authentication) {
        String resolvedScope = scope == null || scope.isBlank()
                ? (institutionId == null ? "GLOBAL_PROVIDER" : "INSTITUTION") : scope;
        if (!("GLOBAL_PROVIDER".equals(resolvedScope) || "INSTITUTION".equals(resolvedScope))
                || ("GLOBAL_PROVIDER".equals(resolvedScope) && institutionId != null)
                || ("INSTITUTION".equals(resolvedScope) && institutionId == null)
                || !AuditAdminAuthorization.canRead(authentication, resolvedScope, institutionId, reason)) {
            return HttpResponse.status(HttpStatus.FORBIDDEN);
        }
        int boundedLimit = limit == null ? 50 : limit;
        if (boundedLimit < 1 || boundedLimit > 100) {
            return HttpResponse.badRequest(Map.of("code", "INVALID_AUDIT_LIMIT",
                    "message", "limit must be between 1 and 100"));
        }
        try {
            UUID queryInstitution = "INSTITUTION".equals(resolvedScope) ? institutionId : null;
            List<AuditIngestionService.AuditEvent> events;
            if (correlationId == null && (cursor == null || cursor.isBlank())) {
                events = "INSTITUTION".equals(resolvedScope)
                        ? service.search(queryInstitution, actorHash, targetId, action, outcome, from, to, boundedLimit)
                        : service.searchGlobal(actorHash, targetId, action, outcome, from, to, boundedLimit);
            } else {
                events = "INSTITUTION".equals(resolvedScope)
                        ? service.search(queryInstitution, actorHash, targetId, action, outcome, from, to, correlationId,
                        cursor, boundedLimit)
                        : service.searchGlobal(actorHash, targetId, action, outcome, from, to, correlationId, cursor,
                        boundedLimit);
            }
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("scope", resolvedScope);
            if (queryInstitution != null) response.put("institutionId", queryInstitution);
            response.put("items", events);
            response.put("nextCursor", events.size() == boundedLimit && !events.isEmpty()
                    ? AuditIngestionService.cursor(events.get(events.size() - 1)) : "");
            return HttpResponse.ok(response);
        } catch (IllegalArgumentException invalidSearch) {
            return HttpResponse.badRequest(Map.of("code", "INVALID_AUDIT_SEARCH",
                    "message", "audit search is invalid"));
        } catch (AuditIngestionService.AuditIngestionException unavailable) {
            return HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    @Get("/events/export")
    public HttpResponse<?> export(@QueryValue("action") @Nullable String action,
                                  @QueryValue("actor") @Nullable String actorHash,
                                  @QueryValue("target") @Nullable UUID targetId,
                                  @QueryValue("outcome") @Nullable String outcome,
                                  @QueryValue("from") @Nullable Instant from,
                                  @QueryValue("to") @Nullable Instant to,
                                  @QueryValue("limit") @Nullable Integer limit,
                                  @QueryValue("format") @Nullable String format,
                                  @Header("X-Access-Reason") @Nullable String reason,
                                  Authentication authentication) {
        UUID institutionId = AuditAccessAuthorization.institution(authentication);
        if (institutionId == null || !AuditAccessAuthorization.canRead(authentication, reason)) {
            return HttpResponse.status(HttpStatus.FORBIDDEN);
        }
        if (format != null && !"csv".equalsIgnoreCase(format)) {
            return HttpResponse.badRequest(Map.of("code", "INVALID_AUDIT_EXPORT_FORMAT",
                    "message", "only csv export is supported"));
        }
        int boundedLimit = limit == null ? 100 : limit;
        if (boundedLimit < 1 || boundedLimit > 100) {
            return HttpResponse.badRequest(Map.of("code", "INVALID_AUDIT_LIMIT",
                    "message", "limit must be between 1 and 100"));
        }
        try {
            StringBuilder csv = new StringBuilder("event_id,actor_hash,institution_id,action,target_id,outcome,occurred_at,correlation_id,retention_class\n");
            for (AuditIngestionService.AuditEvent event : service.search(institutionId, actorHash, targetId, action,
                    outcome, from, to, boundedLimit)) {
                csv.append(csv(event.eventId())).append(',').append(csv(event.actorId())).append(',')
                        .append(csv(event.institutionId())).append(',').append(csv(event.action())).append(',')
                        .append(csv(event.targetId())).append(',').append(csv(event.outcome())).append(',')
                        .append(csv(event.occurredAt())).append(',').append(csv(event.correlationId())).append(',')
                        .append(csv(event.retentionClass())).append('\n');
            }
            return HttpResponse.ok(csv.toString()).contentType(MediaType.TEXT_CSV_TYPE);
        } catch (IllegalArgumentException invalidSearch) {
            return HttpResponse.badRequest(Map.of("code", "INVALID_AUDIT_SEARCH",
                    "message", "audit search is invalid"));
        } catch (AuditIngestionService.AuditIngestionException unavailable) {
            return HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE);
        }
    }

    private static String csv(Object value) {
        String text = value == null ? "" : value.toString();
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }
}
