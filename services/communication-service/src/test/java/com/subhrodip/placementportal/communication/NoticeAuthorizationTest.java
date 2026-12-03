package com.subhrodip.placementportal.communication;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class NoticeAuthorizationTest {
    private static final UUID INSTITUTION = UUID.randomUUID();

    @Test
    void deniesEveryMissingOrAmbiguousTrustBoundary() {
        assertDenied(null, INSTITUTION, "reason", "MFA_RECENT");
        Authentication nullName = (Authentication) Proxy.newProxyInstance(Authentication.class.getClassLoader(),
                new Class<?>[] { Authentication.class }, (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> null;
                    case "getAttributes" -> Map.of("institution_id", INSTITUTION.toString());
                    case "getRoles" -> List.of("ROLE_OPERATOR");
                    default -> null;
                });
        assertDenied(nullName, INSTITUTION, "reason", "MFA_RECENT");
        assertDenied(Authentication.build("", List.of("ROLE_OPERATOR"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "reason", "MFA_RECENT");
        assertDenied(Authentication.build("operator", List.of("ROLE_OPERATOR"), Map.of("institution_id", INSTITUTION.toString())),
                null, "reason", "MFA_RECENT");
        assertDenied(Authentication.build("operator", List.of("ROLE_OPERATOR"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "", "MFA_RECENT");
        assertDenied(Authentication.build("operator", List.of("ROLE_OPERATOR"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, null, "MFA_RECENT");
        assertDenied(Authentication.build("operator", List.of("ROLE_OPERATOR"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "reason", null);
        assertDenied(Authentication.build("operator", List.of("ROLE_OPERATOR"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "reason", "MFA_STALE");
        assertDenied(Authentication.build("operator", List.of("ROLE_OPERATOR"), Map.of()),
                INSTITUTION, "reason", "MFA_RECENT");
        assertDenied(Authentication.build("operator", List.of("ROLE_OPERATOR"), Map.of("institution_id", UUID.randomUUID().toString())),
                INSTITUTION, "reason", "MFA_RECENT");
        assertDenied(Authentication.build("operator", List.of(), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "reason", "MFA_RECENT");
    }

    @Test
    void acceptsOperatorAndProviderSuperAdminRoles() {
        assertDoesNotThrow(() -> NoticeAuthorization.requireOperator(
                Authentication.build("operator", List.of("ROLE_OPERATOR"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "reason", "MFA_RECENT"));
        assertDoesNotThrow(() -> NoticeAuthorization.requireOperator(
                Authentication.build("admin", List.of("ROLE_PROVIDER_SUPER_ADMIN"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "reason", "MFA_RECENT"));
        assertDoesNotThrow(() -> NoticeAuthorization.requireOperator(
                Authentication.build("provider", List.of("platform-super-admin"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "reason", "MFA_RECENT"));
        assertDoesNotThrow(() -> NoticeAuthorization.requireOperator(
                Authentication.build("provider", List.of("ROLE_PLATFORM_SUPER_ADMIN"), Map.of("institution_id", INSTITUTION.toString())),
                INSTITUTION, "reason", "MFA_RECENT"));
    }

    private static void assertDenied(Authentication authentication, UUID institution, String reason, String mfa) {
        assertEquals(NoticeException.Code.FORBIDDEN, assertThrows(NoticeException.class,
                () -> NoticeAuthorization.requireOperator(authentication, institution, reason, mfa)).code());
    }
}
