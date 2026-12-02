package com.subhrodip.placementportal.finance;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.core.annotation.Nullable;
import java.util.UUID;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;

import java.util.Map;
import java.util.function.Supplier;

@Controller("/api/v1/finance")
@Secured(SecurityRule.IS_AUTHENTICATED)
public final class FinanceController {
    private final FinanceService service;

    public FinanceController(FinanceService service) { this.service = service; }

    @Post("/fee-structures")
    public HttpResponse<?> feeStructure(Authentication a, @Header("Idempotency-Key") String key,
                                        @Body FeeStructureCommand c) {
        return execute(() -> service.createFeeStructure(a, key, c), HttpStatus.CREATED);
    }

    @Post("/demands")
    public HttpResponse<?> demand(Authentication a, @Header("Idempotency-Key") String key, @Body DemandCommand c) {
        return execute(() -> service.createDemand(a, key, c), HttpStatus.CREATED);
    }

    @Post("/eligibility")
    public HttpResponse<?> eligibility(Authentication a, @Header("Idempotency-Key") String key,
                                       @Body EligibilityCommand c) {
        return execute(() -> service.setEligibility(a, key, c), HttpStatus.OK);
    }

    @Post("/instalments")
    public HttpResponse<?> instalment(Authentication a, @Header("Idempotency-Key") String key,
                                      @Body InstalmentCommand c) {
        return execute(() -> service.createInstalment(a, key, c), HttpStatus.CREATED);
    }

    @Post("/payments")
    public HttpResponse<?> payment(Authentication a, @Header("Idempotency-Key") String key,
                                   @Header("X-Correlation-Id") @Nullable String correlation,
                                   @Header("traceparent") @Nullable String traceparent,
                                   @Body PaymentCommand c) {
        return execute(() -> service.pay(a, key, c, correlationId(correlation), traceparent), HttpStatus.OK);
    }

    HttpResponse<?> payment(Authentication a, String key, PaymentCommand c) {
        return payment(a, key, null, null, c);
    }

    @Post("/payments/callbacks")
    public HttpResponse<?> callback(Authentication a, @Header("Idempotency-Key") String key,
                                    @Header("X-Correlation-Id") @Nullable String correlation,
                                    @Header("traceparent") @Nullable String traceparent,
                                    @Body CallbackCommand c) {
        return execute(() -> service.callback(a, key, c, correlationId(correlation), traceparent), HttpStatus.OK);
    }

    HttpResponse<?> callback(Authentication a, String key, CallbackCommand c) {
        return callback(a, key, null, null, c);
    }

    @Post("/receipts")
    public HttpResponse<?> receipt(Authentication a, @Header("Idempotency-Key") String key,
                                   @Header("X-Correlation-Id") @Nullable String correlation,
                                   @Header("traceparent") @Nullable String traceparent,
                                   @Body ReceiptCommand c) {
        return execute(() -> service.recordManualReceipt(a, key, c, correlationId(correlation), traceparent), HttpStatus.CREATED);
    }

    HttpResponse<?> receipt(Authentication a, String key, ReceiptCommand c) {
        return receipt(a, key, null, null, c);
    }

    @Post("/outbox/{eventId}/replay")
    public HttpResponse<?> replay(Authentication authentication, @PathVariable UUID eventId, @Body ReplayCommand command) {
        return execute(() -> {
            if (command == null || command.institutionId() == null) throw new FinanceException(FinanceError.INVALID_REQUEST);
            service.replayOutbox(authentication, command.institutionId(), eventId, command.reason());
            return Map.of("status", "PENDING");
        }, HttpStatus.OK);
    }

    public record ReplayCommand(UUID institutionId, String reason) { }

    private static HttpResponse<?> execute(Supplier<Object> action, HttpStatus success) {
        try { return HttpResponse.status(success).body(action.get()); }
        catch (FinanceException e) {
            HttpStatus status = switch (e.error()) {
                case FORBIDDEN -> HttpStatus.FORBIDDEN;
                case NOT_FOUND -> HttpStatus.NOT_FOUND;
                case IDEMPOTENCY_CONFLICT, CALLBACK_CONFLICT, QUARANTINED -> HttpStatus.CONFLICT;
                case PAYMENT_FAILED -> HttpStatus.UNPROCESSABLE_ENTITY;
                case STORAGE_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
                default -> HttpStatus.UNPROCESSABLE_ENTITY;
            };
            return HttpResponse.status(status).contentType("application/problem+json")
                    .body(Map.of("type", "https://errors.placementportal.local/finance/" + e.error().name().toLowerCase(),
                            "title", e.error().name(), "status", status.getCode()));
        }
    }

    private static UUID correlationId(String value) {
        if (value == null || value.isBlank()) return null;
        try { return UUID.fromString(value); }
        catch (IllegalArgumentException invalid) { throw new FinanceException(FinanceError.INVALID_REQUEST); }
    }
}
