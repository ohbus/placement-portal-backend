package com.subhrodip.placementportal.communication;

import java.time.Instant;
import java.util.UUID;

/** PII-minimized delivery audit projection for authorized operators. */
public record DeliveryAuditView(UUID eventId, UUID noticeId, String action, String outcome,
                                UUID correlationId, String traceparent, Instant occurredAt,
                                String integrityHash) {
    static DeliveryAuditView from(AuditEntry entry) {
        return new DeliveryAuditView(entry.eventId(), entry.noticeId(), entry.action(), entry.outcome(),
                entry.correlationId(), entry.traceparent(), entry.occurredAt(), entry.integrityHash());
    }
}
