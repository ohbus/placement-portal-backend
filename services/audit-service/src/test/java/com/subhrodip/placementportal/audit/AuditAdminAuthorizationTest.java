package com.subhrodip.placementportal.audit;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditAdminAuthorizationTest {
    @Test
    void requiresRecentMfaReasonAndMatchingScope() {
        UUID institution = UUID.randomUUID();
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "MFA_RECENT"));
        Authentication operator = Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", institution.toString(), "mfa_assurance", "recent"));
        assertTrue(AuditAdminAuthorization.canRead(provider, "GLOBAL_PROVIDER", null, "review"));
        assertTrue(AuditAdminAuthorization.canRead(provider, "INSTITUTION", institution, "review"));
        assertTrue(AuditAdminAuthorization.canRead(operator, "INSTITUTION", institution, "review"));
        assertFalse(AuditAdminAuthorization.canRead(operator, "GLOBAL_PROVIDER", null, "review"));
        assertFalse(AuditAdminAuthorization.canRead(operator, "INSTITUTION", UUID.randomUUID(), "review"));
        assertFalse(AuditAdminAuthorization.canRead(provider, "INSTITUTION", null, "review"));
        assertFalse(AuditAdminAuthorization.canRead(provider, "INVALID", institution, "review"));
        assertFalse(AuditAdminAuthorization.canRead(provider, "GLOBAL_PROVIDER", null, " "));
        assertFalse(AuditAdminAuthorization.canRead(provider, "GLOBAL_PROVIDER", null, null));
        assertFalse(AuditAdminAuthorization.canRead(Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "MFA_STALE")), "GLOBAL_PROVIDER", null, "review"));
        assertFalse(AuditAdminAuthorization.canRead(null, "GLOBAL_PROVIDER", null, "review"));
        assertFalse(AuditAdminAuthorization.canRead(Authentication.build("provider", List.of("student"),
                Map.of("mfa_assurance", "MFA_RECENT")), "GLOBAL_PROVIDER", null, "review"));
        assertFalse(AuditAdminAuthorization.canRead(Authentication.build("provider", List.of("platform-super-admin"),
                Map.of()), "GLOBAL_PROVIDER", null, "review"));
        assertTrue(AuditAdminAuthorization.canRead(Authentication.build("provider", List.of("ROLE_PLATFORM_SUPER_ADMIN"),
                Map.of("mfa_assurance", "MFA_RECENT")), "GLOBAL_PROVIDER", null, "review"));
        assertTrue(AuditAdminAuthorization.canRead(Authentication.build("provider",
                List.of("student", "platform-super-admin"), Map.of("mfa_assurance", "MFA_RECENT")),
                "GLOBAL_PROVIDER", null, "review"));
        assertNull(AuditAdminAuthorization.institution(null));
        assertNull(AuditAdminAuthorization.institution(Authentication.build("operator", List.of(), Map.of())));
        assertNull(AuditAdminAuthorization.institution(Authentication.build("operator", List.of(),
                Map.of("institution_id", "invalid"))));
    }
}
