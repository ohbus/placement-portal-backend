package com.subhrodip.placementportal.audit;

import io.micronaut.security.authentication.Authentication;

import java.util.UUID;

/** Fail-closed institution scope for audit history access. */
final class AuditAccessAuthorization {
    private AuditAccessAuthorization() {
    }

    static UUID institution(Authentication authentication) {
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()) {
            return null;
        }
        Object claim = authentication.getAttributes().get("institution_id");
        if (claim == null) {
            return null;
        }
        try {
            return UUID.fromString(claim.toString());
        } catch (IllegalArgumentException invalidScope) {
            return null;
        }
    }

    static boolean canRead(Authentication authentication, String reason) {
        return institution(authentication) != null && reason != null && !reason.isBlank()
                && authentication.getRoles().stream().anyMatch(AuditAccessAuthorization::isAuditReader);
    }

    private static boolean isAuditReader(String role) {
        return "audit-reader".equals(role) || "ROLE_AUDIT_READER".equals(role)
                || "institution-operator".equals(role) || "ROLE_OPERATOR".equals(role);
    }
}
