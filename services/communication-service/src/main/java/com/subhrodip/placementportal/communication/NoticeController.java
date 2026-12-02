package com.subhrodip.placementportal.communication;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;

import java.util.Map;
import java.util.List;
import java.util.UUID;

@Controller("/api/v1/notices")
@Secured(SecurityRule.IS_AUTHENTICATED)
public final class NoticeController {
    private final NoticeService noticeService;

    public NoticeController(NoticeService noticeService) {
        this.noticeService = noticeService;
    }

    @Post
    public HttpResponse<?> publish(Authentication authentication,
                                   @Header("Idempotency-Key") String idempotencyKey,
                                   @Header("X-Correlation-Id") String correlationId,
                                   @Header("traceparent") @Nullable String traceparent,
                                   @Header("X-Access-Reason") String reason,
                                   @Header("X-MFA-Assurance") String mfa,
                                   @Body NoticeCommand command) {
        try {
            return HttpResponse.created(noticeService.publish(authentication, idempotencyKey, correlationId,
                    traceparent, reason, mfa, command));
        } catch (NoticeException exception) {
            return problem(exception.code());
        }
    }

    HttpResponse<?> publish(Authentication authentication, String idempotencyKey, String correlationId,
                            String reason, String mfa, NoticeCommand command) {
        return publish(authentication, idempotencyKey, correlationId, null, reason, mfa, command);
    }

    @Get("/{noticeId}")
    public HttpResponse<?> find(Authentication authentication,
                                @PathVariable UUID noticeId,
                                @Header("X-Institution-Id") UUID institutionId,
                                @Header("X-Access-Reason") String reason,
                                @Header("X-MFA-Assurance") String mfa) {
        try {
            return HttpResponse.ok(noticeService.find(authentication, institutionId, noticeId, reason, mfa));
        } catch (NoticeException exception) {
            return problem(exception.code());
        }
    }

    @Post("/{noticeId}/replay")
    public HttpResponse<?> replay(Authentication authentication,
                                  @PathVariable UUID noticeId,
                                  @Header("X-Institution-Id") UUID institutionId,
                                  @Header("Idempotency-Key") String idempotencyKey,
                                  @Header("X-Access-Reason") String reason,
                                  @Header("X-MFA-Assurance") String mfa) {
        try {
            return HttpResponse.ok(noticeService.replay(authentication, institutionId, noticeId, idempotencyKey,
                    reason, mfa));
        } catch (NoticeException exception) {
            return problem(exception.code());
        }
    }

    @Get("/audit")
    public HttpResponse<?> searchAudit(Authentication authentication,
                                       @Header("X-Institution-Id") UUID institutionId,
                                       @Header("X-Correlation-Id") String correlationId,
                                       @Header("traceparent") @Nullable String traceparent,
                                       @Header("X-Access-Reason") String reason,
                                       @Header("X-MFA-Assurance") String mfa,
                                       @QueryValue(defaultValue = "50") int limit,
                                       @QueryValue(defaultValue = "0") int offset) {
        try {
            List<DeliveryAuditView> entries = noticeService.searchAudit(authentication, institutionId, correlationId,
                    traceparent, limit, offset, reason, mfa);
            return HttpResponse.ok(entries);
        } catch (NoticeException exception) {
            return problem(exception.code());
        }
    }

    HttpResponse<?> replay(Authentication authentication, UUID noticeId, UUID institutionId,
                           String reason, String mfa) {
        try {
            return HttpResponse.ok(noticeService.replay(authentication, institutionId, noticeId, reason, mfa));
        } catch (NoticeException exception) {
            return problem(exception.code());
        }
    }

    private static HttpResponse<?> problem(NoticeException.Code code) {
        HttpStatus status = switch (code) {
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case IDEMPOTENCY_CONFLICT -> HttpStatus.CONFLICT;
            case STORAGE_UNAVAILABLE, ADAPTER_UNAVAILABLE, RETRY_EXHAUSTED -> HttpStatus.SERVICE_UNAVAILABLE;
            case INVALID_REQUEST -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        return HttpResponse.status(status).contentType("application/problem+json")
                .body(Map.of("type", "https://errors.placementportal.local/communication/"
                                + code.name().toLowerCase(),
                        "title", code.name(), "status", status.getCode()));
    }
}
