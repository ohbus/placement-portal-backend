package com.subhrodip.placementportal.finance;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FinanceStructuredLogTest {
    @Test
    void paymentLogCarriesOnlyBoundedCorrelationFields() {
        UUID institution = UUID.fromString("00000000-0000-0000-0000-000000000101");
        UUID demand = UUID.fromString("00000000-0000-0000-0000-000000000401");
        UUID payment = UUID.fromString("00000000-0000-0000-0000-000000000501");
        UUID correlation = UUID.fromString("00000000-0000-0000-0000-000000000601");
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

        String message = FinanceStructuredLog.payment("SUCCEEDED", institution, demand, payment, correlation, traceparent);

        assertTrue(message.contains("outcome=SUCCEEDED"));
        assertTrue(message.contains("institution_id=" + institution));
        assertTrue(message.contains("demand_id=" + demand));
        assertTrue(message.contains("payment_id=" + payment));
        assertTrue(message.contains("correlation_id=" + correlation));
        assertTrue(message.contains("traceparent=" + traceparent));
        assertFalse(message.contains("amount"));
        assertFalse(message.contains("reason"));
        assertFalse(message.contains("provider"));
        assertFalse(message.contains("select "));
    }

    @Test
    void malformedTraceCannotInjectIntoLog() {
        String message = FinanceStructuredLog.accountingDelivery("RETRY", UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), "bad\ntraceparent=secret");

        assertTrue(message.endsWith("traceparent=absent"));
        assertFalse(message.contains("secret"));
    }
}
