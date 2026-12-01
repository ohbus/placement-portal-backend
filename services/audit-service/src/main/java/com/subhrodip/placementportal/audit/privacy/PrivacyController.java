package com.subhrodip.placementportal.audit.privacy;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

import java.util.Map;
import java.util.Locale;
import java.util.UUID;

@Controller("/api/v1")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
public final class PrivacyController {
    private final PrivacyRuntimeService service;

    public PrivacyController(PrivacyRuntimeService service) {
        this.service = service;
    }

    @Post("/privacy/verifications")
    public HttpResponse<?> verify(@Body PrivacyDtos.VerificationCommand command,
                                  @Header("Idempotency-Key") String idempotencyKey,
                                  @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                  Authentication authentication) {
        try {
            return HttpResponse.created(service.verify(command, idempotencyKey, authentication,
                    correlationId == null ? UUID.randomUUID() : correlationId));
        } catch (PrivacyRuntimeException exception) {
            return problem(exception);
        }
    }

    @Post("/privacy/requests/access")
    public HttpResponse<?> access(@Body PrivacyDtos.RequestCommand command,
                                  @Header("Idempotency-Key") String idempotencyKey,
                                  @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                  Authentication authentication) {
        return submit("ACCESS", command, idempotencyKey, correlationId, authentication);
    }

    @Post("/privacy/requests/portability")
    public HttpResponse<?> portability(@Body PrivacyDtos.RequestCommand command,
                                      @Header("Idempotency-Key") String idempotencyKey,
                                      @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                      Authentication authentication) {
        return submit("PORTABILITY", command, idempotencyKey, correlationId, authentication);
    }

    @Post("/privacy/requests/rectification")
    public HttpResponse<?> rectification(@Body PrivacyDtos.RequestCommand command,
                                         @Header("Idempotency-Key") String idempotencyKey,
                                         @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                         Authentication authentication) {
        return submit("RECTIFICATION", command, idempotencyKey, correlationId, authentication);
    }

    @Post("/privacy/requests/restriction")
    public HttpResponse<?> restriction(@Body PrivacyDtos.RequestCommand command,
                                       @Header("Idempotency-Key") String idempotencyKey,
                                       @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                       Authentication authentication) {
        return submit("RESTRICTION", command, idempotencyKey, correlationId, authentication);
    }

    @Post("/privacy/requests/objection")
    public HttpResponse<?> objection(@Body PrivacyDtos.RequestCommand command,
                                     @Header("Idempotency-Key") String idempotencyKey,
                                     @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                     Authentication authentication) {
        return submit("OBJECTION", command, idempotencyKey, correlationId, authentication);
    }

    @Post("/privacy/requests/erasure-anonymization")
    public HttpResponse<?> erasure(@Body PrivacyDtos.RequestCommand command,
                                   @Header("Idempotency-Key") String idempotencyKey,
                                   @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                   Authentication authentication) {
        return submit("ERASURE", command, idempotencyKey, correlationId, authentication);
    }

    private HttpResponse<?> submit(String type, PrivacyDtos.RequestCommand command,
                                   String idempotencyKey, UUID correlationId,
                                   Authentication authentication) {
        try {
            PrivacyOperations.RequestType requestType = PrivacyOperations.RequestType.valueOf(
                    type.replace('-', '_').toUpperCase(Locale.ROOT));
            return HttpResponse.created(service.submit(requestType, command, idempotencyKey, authentication,
                    correlationId == null ? UUID.randomUUID() : correlationId));
        } catch (IllegalArgumentException exception) {
            return problem(new PrivacyRuntimeException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_PRIVACY_REQUEST", "unsupported privacy request type"));
        } catch (PrivacyRuntimeException exception) {
            return problem(exception);
        }
    }

    @Post("/privacy/consents/withdraw")
    public HttpResponse<?> withdrawConsent(@Body PrivacyDtos.ConsentWithdrawalCommand command,
                                           @Header("Idempotency-Key") String idempotencyKey,
                                           @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                           Authentication authentication) {
        try {
            return HttpResponse.ok(service.withdrawConsent(command, authentication, idempotencyKey,
                    correlationId == null ? UUID.randomUUID() : correlationId));
        } catch (PrivacyRuntimeException exception) {
            return problem(exception);
        }
    }

    @Get("/privacy/requests/{requestId}")
    public HttpResponse<?> status(@PathVariable UUID requestId, @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                  Authentication authentication) {
        try {
            return HttpResponse.ok(service.status(requestId, authentication, correlationId == null ? UUID.randomUUID() : correlationId));
        } catch (PrivacyRuntimeException exception) {
            return problem(exception);
        }
    }

    @Post("/admin/privacy/requests/{requestId}/approve")
    public HttpResponse<?> approve(@PathVariable UUID requestId, @Body PrivacyDtos.AdminCommand command,
                                   @Header("Idempotency-Key") String idempotencyKey,
                                   @Header("X-Access-Reason") String reason,
                                   @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                   Authentication authentication) {
        return decide(requestId, true, command, idempotencyKey, reason, correlationId, authentication);
    }

    @Post("/admin/privacy/requests/{requestId}/reject")
    public HttpResponse<?> reject(@PathVariable UUID requestId, @Body PrivacyDtos.AdminCommand command,
                                  @Header("Idempotency-Key") String idempotencyKey,
                                  @Header("X-Access-Reason") String reason,
                                  @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                  Authentication authentication) {
        return decide(requestId, false, command, idempotencyKey, reason, correlationId, authentication);
    }

    private HttpResponse<?> decide(UUID requestId, boolean approve, PrivacyDtos.AdminCommand command,
                                  String idempotencyKey,
                                  String reason,
                                  UUID correlationId,
                                  Authentication authentication) {
        try {
            return HttpResponse.ok(service.decide(requestId, approve, command, authentication, reason,
                    correlationId == null ? UUID.randomUUID() : correlationId, idempotencyKey));
        } catch (PrivacyRuntimeException exception) {
            return problem(exception);
        }
    }

    @Post("/admin/privacy/requests/{requestId}/export")
    public HttpResponse<?> export(@PathVariable UUID requestId, @Body PrivacyDtos.ExportCommand command,
                                  @Header("Idempotency-Key") String idempotencyKey,
                                  @Header("X-Access-Reason") String reason,
                                  @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                  Authentication authentication) {
        try {
            return HttpResponse.created(service.export(requestId, command, authentication, reason, idempotencyKey,
                    correlationId == null ? UUID.randomUUID() : correlationId));
        } catch (PrivacyRuntimeException exception) {
            return problem(exception);
        }
    }

    @Get("/privacy/requests/{requestId}/artifacts/{artifactId}")
    public HttpResponse<?> download(@PathVariable UUID requestId, @PathVariable UUID artifactId,
                                    @Header("X-Download-Capability") String capability,
                                    @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                    Authentication authentication) {
        try {
            return HttpResponse.ok(service.download(requestId, artifactId, capability, authentication,
                            correlationId == null ? UUID.randomUUID() : correlationId))
                    .contentType(MediaType.of("application/octet-stream"));
        } catch (PrivacyRuntimeException exception) {
            return problem(exception);
        }
    }

    @Post("/admin/privacy/notices")
    public HttpResponse<?> notices(@Body PrivacyDtos.GovernanceCommand command,
                                   @Header("Idempotency-Key") String idempotencyKey,
                                   @Header("X-Access-Reason") String reason,
                                   @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                   Authentication authentication) {
        return governance("privacy-notices", command, idempotencyKey, reason, correlationId, authentication);
    }

    @Post("/admin/privacy/policies")
    public HttpResponse<?> policies(@Body PrivacyDtos.GovernanceCommand command,
                                    @Header("Idempotency-Key") String idempotencyKey,
                                    @Header("X-Access-Reason") String reason,
                                    @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                    Authentication authentication) {
        return governance("privacy-policies", command, idempotencyKey, reason, correlationId, authentication);
    }

    @Post("/admin/privacy/retention-policies")
    public HttpResponse<?> retentionPolicies(@Body PrivacyDtos.GovernanceCommand command,
                                             @Header("Idempotency-Key") String idempotencyKey,
                                             @Header("X-Access-Reason") String reason,
                                             @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                             Authentication authentication) {
        return governance("privacy-retention-policies", command, idempotencyKey, reason, correlationId, authentication);
    }

    @Post("/admin/privacy/holds")
    public HttpResponse<?> holds(@Body PrivacyDtos.GovernanceCommand command,
                                 @Header("Idempotency-Key") String idempotencyKey,
                                 @Header("X-Access-Reason") String reason,
                                 @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                 Authentication authentication) {
        return governance("privacy-holds", command, idempotencyKey, reason, correlationId, authentication);
    }

    @Post("/admin/privacy/transfers")
    public HttpResponse<?> transfers(@Body PrivacyDtos.GovernanceCommand command,
                                     @Header("Idempotency-Key") String idempotencyKey,
                                     @Header("X-Access-Reason") String reason,
                                     @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                     Authentication authentication) {
        return governance("privacy-transfers", command, idempotencyKey, reason, correlationId, authentication);
    }

    @Post("/admin/privacy/processing-activities")
    public HttpResponse<?> processingActivities(@Body PrivacyDtos.GovernanceCommand command,
                                                @Header("Idempotency-Key") String idempotencyKey,
                                                @Header("X-Access-Reason") String reason,
                                                @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                                Authentication authentication) {
        return governance("privacy-processing-activities", command, idempotencyKey, reason, correlationId, authentication);
    }

    @Post("/admin/privacy/dpias")
    public HttpResponse<?> dpias(@Body PrivacyDtos.GovernanceCommand command,
                                 @Header("Idempotency-Key") String idempotencyKey,
                                 @Header("X-Access-Reason") String reason,
                                 @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                 Authentication authentication) {
        return governance("privacy-dpias", command, idempotencyKey, reason, correlationId, authentication);
    }

    @Post("/admin/privacy/breaches")
    public HttpResponse<?> breaches(@Body PrivacyDtos.GovernanceCommand command,
                                    @Header("Idempotency-Key") String idempotencyKey,
                                    @Header("X-Access-Reason") String reason,
                                    @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                    Authentication authentication) {
        return governance("privacy-breaches", command, idempotencyKey, reason, correlationId, authentication);
    }

    @Post("/admin/privacy/data-inventory")
    public HttpResponse<?> dataInventory(@Body PrivacyDtos.GovernanceCommand command,
                                         @Header("Idempotency-Key") String idempotencyKey,
                                         @Header("X-Access-Reason") String reason,
                                         @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                         Authentication authentication) {
        return governance("privacy-data-inventory", command, idempotencyKey, reason, correlationId, authentication);
    }

    @Post("/admin/privacy/consent-records")
    public HttpResponse<?> consentRecords(@Body PrivacyDtos.GovernanceCommand command,
                                          @Header("Idempotency-Key") String idempotencyKey,
                                          @Header("X-Access-Reason") String reason,
                                          @Header("X-Correlation-Id") @Nullable UUID correlationId,
                                          Authentication authentication) {
        return governance("privacy-consent-records", command, idempotencyKey, reason, correlationId, authentication);
    }

    private HttpResponse<?> governance(String operation, PrivacyDtos.GovernanceCommand command,
                                      String idempotencyKey,
                                      String reason,
                                      UUID correlationId,
                                      Authentication authentication) {
        try {
            return HttpResponse.created(service.governance(operation, command, authentication, reason, idempotencyKey,
                    correlationId == null ? UUID.randomUUID() : correlationId));
        } catch (PrivacyRuntimeException exception) {
            return problem(exception);
        }
    }

    private static HttpResponse<?> problem(PrivacyRuntimeException exception) {
        return HttpResponse.status(exception.status())
                .contentType(MediaType.of("application/problem+json"))
                .body(Map.of("type", "https://errors.placementportal.local/" + exception.code(),
                        "title", exception.code(), "status", exception.status().getCode(), "code", exception.code(),
                        "detail", exception.getMessage()));
    }
}
