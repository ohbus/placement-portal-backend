package com.subhrodip.placementportal.finance;

import java.util.UUID;

/** Builds bounded finance log messages without business payloads or exception text. */
final class FinanceStructuredLog {
    private static final String TRACEPARENT = "^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$";

    private FinanceStructuredLog() {
    }

    static String payment(String outcome, UUID institutionId, UUID demandId, UUID paymentId,
                          UUID correlationId, String traceparent) {
        return "finance_payment outcome=" + bounded(outcome)
                + " institution_id=" + bounded(institutionId)
                + " demand_id=" + bounded(demandId)
                + " payment_id=" + bounded(paymentId)
                + " correlation_id=" + bounded(correlationId)
                + " traceparent=" + boundedTrace(traceparent);
    }

    static String accountingDelivery(String outcome, UUID institutionId, UUID demandId,
                                     UUID eventId, UUID correlationId, String traceparent) {
        return "finance_accounting_delivery outcome=" + bounded(outcome)
                + " institution_id=" + bounded(institutionId)
                + " demand_id=" + bounded(demandId)
                + " event_id=" + bounded(eventId)
                + " correlation_id=" + bounded(correlationId)
                + " traceparent=" + boundedTrace(traceparent);
    }

    private static String bounded(Object value) {
        return value == null ? "absent" : value.toString();
    }

    private static String boundedTrace(String value) {
        return value != null && value.matches(TRACEPARENT) ? value : "absent";
    }
}
