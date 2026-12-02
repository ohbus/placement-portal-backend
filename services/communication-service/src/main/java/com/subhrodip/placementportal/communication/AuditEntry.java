package com.subhrodip.placementportal.communication;

import java.time.Instant;
import java.util.UUID;

public record AuditEntry(
        UUID eventId,
        UUID institutionId,
        UUID noticeId,
        String actorReference,
        String action,
        String outcome,
        String reason,
        UUID correlationId,
        String traceparent,
        Instant occurredAt,
        String previousIntegrityHash,
        String integrityHash) {
    public AuditEntry(UUID eventId, UUID institutionId, UUID noticeId, String actorReference, String action,
                      String outcome, String reason, UUID correlationId, Instant occurredAt,
                      String previousIntegrityHash, String integrityHash) {
        this(eventId, institutionId, noticeId, actorReference, action, outcome, reason, correlationId, null,
                occurredAt, previousIntegrityHash, integrityHash);
    }
}
