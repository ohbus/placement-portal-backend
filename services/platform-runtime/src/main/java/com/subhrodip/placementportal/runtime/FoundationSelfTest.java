package com.subhrodip.placementportal.runtime;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public final class FoundationSelfTest {
    public static void main(String[] args) {
        UUID eventId = UUID.randomUUID();
        UUID institutionId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();
        CorrelationContext context = new CorrelationContext(correlationId, "00-" + "a".repeat(32) + "-" + "b".repeat(16) + "-01", institutionId, "synthetic-actor");
        new CloudEventEnvelope(eventId, "student.enrolled", "admissions-student-service", Instant.now(), "student", "v1",
                UUID.randomUUID(), institutionId, "synthetic-actor", correlationId, UUID.randomUUID(), Map.of("studentId", UUID.randomUUID().toString()));
        assert new DeliveryLedger().accept(eventId);
        DeliveryLedger ledger = new DeliveryLedger();
        assert ledger.accept(eventId);
        assert !ledger.accept(eventId);
        RetryState retry = new RetryState(0, 2, Instant.EPOCH, null).next(Instant.EPOCH, "DEPENDENCY_DOWN").next(Instant.EPOCH, "DEPENDENCY_DOWN");
        assert retry.exhausted();
        new DlqMetadata(eventId, "student.enrolled.v1", 0, 1, 2, Instant.EPOCH, "POISONED", context);
        new ReplayAuthorization("synthetic-admin", true, true, "replay synthetic poisoned event").requireAuthorized();
        System.out.println("foundation self-check passed");
    }
}
