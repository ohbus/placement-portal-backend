package com.subhrodip.placementportal.finance;

import io.micronaut.http.HttpStatus;
import io.micronaut.http.HttpResponse;
import io.micronaut.security.authentication.Authentication;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class FinanceControllerTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID DEMAND = UUID.fromString("00000000-0000-0000-0000-000000000201");
    private final FinanceController controller = new FinanceController(new FinanceService(null, new FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed"), new SimpleMeterRegistry()));

    @Test
    void malformedCommandsReturnProblemResponses() {
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.feeStructure(operator(), "fee-key-1", null).getStatus());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.demand(operator(), "demand-key-1", null).getStatus());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.instalment(operator(), "instalment-key-1", null).getStatus());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.payment(operator(), "payment-key-1", null).getStatus());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.callback(operator(), "callback-key-1", null).getStatus());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.receipt(operator(), "receipt-key-1", null).getStatus());
    }

    @Test
    void validCommandsWithoutIdentityAreForbidden() {
        DemandCommand demand = new DemandCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(),
                new BigDecimal("20.00"), BigDecimal.ZERO, "2026-09-01", "reason");
        PaymentCommand payment = new PaymentCommand(INSTITUTION, DEMAND, new BigDecimal("10.00"), "SUCCESS",
                "provider", "reason");
        CallbackCommand callback = new CallbackCommand(INSTITUTION, DEMAND, new BigDecimal("10.00"), "provider",
                "SUCCESS", "reason");
        assertEquals(HttpStatus.FORBIDDEN, controller.demand(null, "demand-key-2", demand).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.payment(null, "payment-key-2", payment).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.callback(null, "callback-key-2", callback).getStatus());
    }

    @Test
    void mapsEveryFinanceFailureToProblemStatus() throws Exception {
        Method execute = FinanceController.class.getDeclaredMethod("execute", Supplier.class, HttpStatus.class);
        execute.setAccessible(true);
        assertEquals(HttpStatus.FORBIDDEN, status(execute, FinanceError.FORBIDDEN));
        assertEquals(HttpStatus.NOT_FOUND, status(execute, FinanceError.NOT_FOUND));
        assertEquals(HttpStatus.CONFLICT, status(execute, FinanceError.IDEMPOTENCY_CONFLICT));
        assertEquals(HttpStatus.CONFLICT, status(execute, FinanceError.CALLBACK_CONFLICT));
        assertEquals(HttpStatus.CONFLICT, status(execute, FinanceError.QUARANTINED));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(execute, FinanceError.PAYMENT_FAILED));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, status(execute, FinanceError.STORAGE_UNAVAILABLE));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, status(execute, FinanceError.INVALID_REQUEST));
    }

    private static HttpStatus status(Method execute, FinanceError error)
            throws InvocationTargetException, IllegalAccessException {
        HttpResponse<?> response = (HttpResponse<?>) execute.invoke(null,
                (Supplier<Object>) () -> { throw new FinanceException(error); }, HttpStatus.OK);
        return response.getStatus();
    }

    private static Authentication operator() {
        return Authentication.build("operator", Map.of("institution_id", INSTITUTION.toString(),
                "mfa_assurance", "RECENT"));
    }
}
