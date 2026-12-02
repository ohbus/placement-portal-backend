package com.subhrodip.placementportal.admin;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdminAuthorizationTest {
    private final AdminAuthorization authorization = new AdminAuthorization();
    private final UUID institutionId = UUID.randomUUID();

    @Test
    void institutionOperatorCanReadOwnInstitution() {
        Authentication authentication = Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", institutionId.toString(), "mfa_assurance", "configured"));
        assertTrue(authorization.canRead(authentication, institutionId, null));
        assertFalse(authorization.canRead(authentication, UUID.randomUUID(), null));
    }

    @Test
    void providerGlobalReadRequiresRecentMfaAndReason() {
        Authentication authentication = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "recent"));
        assertTrue(authorization.canRead(authentication, null, "support"));
        assertFalse(authorization.canRead(authentication, null, null));
    }

    @Test
    void institutionOperatorCannotReadGlobalProviderScope() {
        Authentication operator = Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", institutionId.toString(), "mfa_assurance", "recent"));
        assertFalse(authorization.canRead(operator, null, "support"));
    }

    @Test
    void unknownOrMissingAuthenticationFailsClosed() {
        assertFalse(authorization.canRead(null, institutionId, "support"));
        Authentication authentication = Authentication.build("user", List.of("student"), Map.of());
        assertFalse(authorization.canRead(authentication, institutionId, "support"));
        assertFalse(authorization.visibleScope(authentication, institutionId).equals(institutionId.toString()));
    }
    @Test
    void providerReasonAndMfaAreRequiredForGlobalAndInstitutionReads() {
        for (String role : List.of("platform-super-admin", "ROLE_PLATFORM_SUPER_ADMIN")) {
            for (String assurance : List.of("recent", "MFA_RECENT")) {
                Authentication provider = Authentication.build("provider", List.of(role),
                        Map.of("mfa_assurance", assurance));
                for (UUID scope : new UUID[]{null, institutionId}) {
                    assertTrue(authorization.canRead(provider, scope, "synthetic support"));
                    assertFalse(authorization.canRead(provider, scope, null));
                    assertFalse(authorization.canRead(provider, scope, " "));
                }
            }
            for (Map<String, Object> attributes : List.of(Map.<String, Object>of(),
                    Map.<String, Object>of("mfa_assurance", "configured"))) {
                Authentication provider = Authentication.build("provider", List.of(role), attributes);
                assertFalse(authorization.canRead(provider, null, "support"));
                assertFalse(authorization.canRead(provider, institutionId, "support"));
            }
        }
    }

    @Test
    void visibleScopeRequiresProviderRoleAndMatchingInstitution() {
        assertEquals("DENIED", authorization.visibleScope(null, institutionId));
        for (String role : List.of("institution-operator", "ROLE_INSTITUTION_OPERATOR")) {
            Authentication operator = Authentication.build("operator", List.of(role),
                    Map.of("institution_id", institutionId.toString()));
            assertEquals(institutionId.toString(), authorization.visibleScope(operator, institutionId));
            assertEquals("DENIED", authorization.visibleScope(operator, UUID.randomUUID()));
            assertEquals("DENIED", authorization.visibleScope(operator, null));
            assertFalse(authorization.canRead(Authentication.build("operator", List.of(role), Map.of()),
                    institutionId, "support"));
        }
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"));
        assertEquals("GLOBAL_PROVIDER", authorization.visibleScope(provider, null));
        assertEquals(institutionId.toString(), authorization.visibleScope(provider, institutionId));
    }

    @Test
    void replayRequiresProviderMfaReasonAndBoundedIdempotency() {
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "recent"));
        assertTrue(authorization.canReplay(provider, "support", "replay-0001"));
        assertFalse(authorization.canReplay(provider, null, "replay-0001"));
        assertFalse(authorization.canReplay(provider, " ", "replay-0001"));
        assertFalse(authorization.canReplay(provider, "support", null));
        assertFalse(authorization.canReplay(provider, "support", "short"));
        assertFalse(authorization.canReplay(provider, "support", "x".repeat(129)));
        assertFalse(authorization.canReplay(null, "support", "replay-0001"));
        assertFalse(authorization.canReplay(Authentication.build("operator", List.of("institution-operator"),
                Map.of("mfa_assurance", "recent")), "support", "replay-0001"));
        assertFalse(authorization.canReplay(Authentication.build("provider", List.of("platform-super-admin"),
                Map.of()), "support", "replay-0001"));

        UUID institution = UUID.randomUUID();
        Authentication operator = Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", institution.toString(), "mfa_assurance", "recent"));
        assertTrue(authorization.canReplay(operator, "support", "replay-0001", "INSTITUTION", institution));
        assertFalse(authorization.canReplay(operator, "support", "replay-0001", "INSTITUTION", null));
        assertFalse(authorization.canReplay(operator, "support", "replay-0001", "INSTITUTION", UUID.randomUUID()));
        assertFalse(authorization.canReplay(operator, "support", "replay-0001", "GLOBAL_PROVIDER", null));
        assertFalse(authorization.canReplay(operator, "support", "replay-0001", "UNKNOWN", institution));
        assertFalse(authorization.canReplay(Authentication.build("student", List.of("student"),
                Map.of("mfa_assurance", "recent")), "support", "replay-0001", "INSTITUTION", institution));
    }

}
