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
        Instant occurredAt,
        String previousIntegrityHash,
        String integrityHash) {
}
