package com.subhrodip.placementportal.audit;

import io.micronaut.security.authentication.Authentication;

import java.util.UUID;

final class AuditAdminAuthorization {
    private AuditAdminAuthorization() {
    }

    static boolean canRead(Authentication authentication, String scope, UUID institutionId, String reason) {
        if (authentication == null || reason == null || reason.isBlank() || !hasMfa(authentication)) return false;
        if ("GLOBAL_PROVIDER".equals(scope)) return hasPlatformRole(authentication);
        if (!"INSTITUTION".equals(scope) || institutionId == null) return false;
        return hasPlatformRole(authentication) || institutionId.equals(institution(authentication));
    }

    static UUID institution(Authentication authentication) {
        if (authentication == null) return null;
        Object value = authentication.getAttributes().get("institution_id");
        try {
            return value == null ? null : UUID.fromString(value.toString());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static boolean hasMfa(Authentication authentication) {
        Object assurance = authentication.getAttributes().get("mfa_assurance");
        return "recent".equalsIgnoreCase(String.valueOf(assurance))
                || "MFA_RECENT".equalsIgnoreCase(String.valueOf(assurance));
    }

    private static boolean hasPlatformRole(Authentication authentication) {
        return authentication.getRoles().contains("platform-super-admin")
                || authentication.getRoles().contains("ROLE_PLATFORM_SUPER_ADMIN");
    }
}
