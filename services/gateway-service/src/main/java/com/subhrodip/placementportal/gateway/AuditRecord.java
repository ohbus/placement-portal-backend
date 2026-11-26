package com.subhrodip.placementportal.gateway;

import java.time.Instant;
import java.util.UUID;

public record AuditRecord(UUID auditId, String actorIssuer, String actorSubject, String action,
                          String outcome, UUID targetId, String scope, UUID institutionId,
                          UUID correlationId, String traceparent, Instant createdAt) {
}
