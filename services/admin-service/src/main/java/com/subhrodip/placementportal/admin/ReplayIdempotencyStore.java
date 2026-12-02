package com.subhrodip.placementportal.admin;

import jakarta.inject.Singleton;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Keeps replay command responses stable for retries handled by one BFF instance.
 * shortcut: process-local deduplication, replace with a shared replay store before horizontal scaling.
 */
@Singleton
final class ReplayIdempotencyStore {
    private final Map<String, ReplayResult> records = new HashMap<>();

    synchronized ReplayResult claim(String principal, String scope, UUID institutionId, String idempotencyKey,
                                     UUID dlqRecordId, UUID requestedCorrelationId) {
        String key = String.join("|", principal, scope, String.valueOf(institutionId), idempotencyKey);
        ReplayResult existing = records.get(key);
        if (existing != null) {
            return existing.dlqRecordId().equals(dlqRecordId)
                    ? existing.withStatus("DUPLICATE") : ReplayResult.conflict();
        }
        ReplayResult accepted = new ReplayResult("ACCEPTED", UUID.randomUUID(),
                requestedCorrelationId == null ? UUID.randomUUID() : requestedCorrelationId, dlqRecordId);
        records.put(key, accepted);
        return accepted;
    }

    record ReplayResult(String status, UUID commandId, UUID correlationId, UUID dlqRecordId) {
        static ReplayResult conflict() {
            return new ReplayResult("CONFLICT", null, null, null);
        }

        ReplayResult withStatus(String nextStatus) {
            return new ReplayResult(nextStatus, commandId, correlationId, dlqRecordId);
        }
    }
}
