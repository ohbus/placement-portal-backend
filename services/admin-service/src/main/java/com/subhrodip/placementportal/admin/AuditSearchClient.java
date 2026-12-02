package com.subhrodip.placementportal.admin;

import java.util.Map;
import java.util.UUID;
import java.util.List;

interface AuditSearchClient {
    Map<String, Object> search(String bearer, String reason, String correlation, String from, String to, int limit,
                               String scope, UUID institutionId);

    static AuditSearchClient empty() {
        return (bearer, reason, correlation, from, to, limit, scope, institutionId) -> Map.of(
                "scope", scope, "items", List.of(), "nextCursor", "");
    }
}
