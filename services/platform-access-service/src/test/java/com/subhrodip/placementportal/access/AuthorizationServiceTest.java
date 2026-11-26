package com.subhrodip.placementportal.access;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthorizationServiceTest {
    private static final String SYNTHETIC_MFA_SOURCE = "synthetic-test-only";
    @Test
    void mapsIssuerAndSubjectAndDoesNotUseEmailAsIdentity() {
        AuthorizationService service = service();
        Authentication authentication = Authentication.build(
                "subject-123",
                List.of("platform-super-admin"),
                Map.of("iss", "https://issuer.example/realms/hei", "email", "mutable@example.test", "mfa_assurance", "MFA_RECENT",
                        "mfa_assurance_source", SYNTHETIC_MFA_SOURCE));

        AuthorizationService.Principal principal = service.principal(authentication);

        assertEquals("https://issuer.example/realms/hei", principal.issuer());
        assertEquals("subject-123", principal.subject());
        assertTrue(principal.superAdmin());
        assertTrue(principal.mfaRecent());
    }

    @Test
    void requiresMfaForProviderAdministration() {
        AuthorizationService service = service();
        Authentication authentication = Authentication.build(
                "subject-123", List.of("platform-super-admin"), Map.of("iss", "https://issuer.example", "acr", "1"));

        boolean denied = false;
        try {
            service.requireGlobalMutation(authentication, "support investigation");
        } catch (AuthorizationService.AccessDeniedException expected) {
            denied = true;
        }
        assertTrue(denied);
        assertFalse(service.principal(authentication).mfaRecent());
    }

    @Test
    void mapsKeycloakRealmAccessSuperAdminRoleWithoutUsingOtherClaims() {
        AuthorizationService service = service();
        Authentication authentication = Authentication.build(
                "subject-123", List.of(), Map.of(
                        "iss", "https://issuer.example/realms/hei",
                        "email", "ordinary-user@example.test",
                        "realm_access", Map.of("roles", List.of("platform-super-admin")),
                        "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", SYNTHETIC_MFA_SOURCE));

        AuthorizationService.Principal principal = service.principal(authentication);

        assertTrue(principal.superAdmin());
        assertTrue(principal.mfaRecent());

        Authentication unrelatedRole = Authentication.build(
                "subject-456", List.of(), Map.of(
                        "iss", "https://issuer.example/realms/hei",
                        "realm_access", Map.of("roles", List.of("platform-admin")),
                        "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", SYNTHETIC_MFA_SOURCE));
        assertFalse(service.principal(unrelatedRole).superAdmin());
    }

    @Test
    void requiresExplicitRecentMfaAssuranceForProviderAdministration() {
        AuthorizationService service = service();
        Authentication authentication = Authentication.build(
                "subject-123", List.of("platform-super-admin"),
                Map.of("iss", "https://issuer.example", "acr", "2"));

        assertThrows(AuthorizationService.AccessDeniedException.class,
                () -> service.requireGlobalMutation(authentication, "support investigation"));
        assertFalse(service.principal(authentication).mfaRecent());
    }

    @Test
    void doesNotUseInstitutionMembershipWhenSuperAdminMfaIsStale() {
        AuthorizationService service = service();
        Authentication authentication = Authentication.build(
                "subject-123", List.of("platform-super-admin"),
                Map.of("iss", "https://issuer.example"));

        assertFalse(service.hasInstitutionMembership(authentication, UUID.randomUUID()));
    }

    @Test
    void superAdminWithoutRecentMfaCannotFallBackToInstitutionMembership() {
        AuthorizationService service = service();
        Authentication authentication = Authentication.build(
                "subject-123", List.of("platform-super-admin"),
                Map.of("iss", "https://issuer.example", "mfa_assurance", "MFA_REQUIRED"));

        assertFalse(service.hasInstitutionMembership(authentication, UUID.randomUUID()));
    }

    @Test
    void rejectsMissingIssuerInsteadOfCreatingAnUnscopedPrincipal() {
        AuthorizationService service = service();
        Authentication authentication = Authentication.build("subject-123", List.of(), Map.of());

        assertThrows(AuthorizationService.AccessDeniedException.class, () -> service.principal(authentication));
    }

    @Test
    void rejectsOverlongReasonBeforeAuthenticationLookup() {
        AuthorizationService service = service();
        Authentication authentication = Authentication.build("subject-123", List.of(), Map.of());

        AuthorizationService.AccessDeniedException exception = assertThrows(
                AuthorizationService.AccessDeniedException.class,
                () -> service.requireGlobalMutation(authentication, "x".repeat(501)));

        assertEquals(PlatformError.INVALID_REQUEST, exception.error());
    }

    @Test
    void rejectsRecentMfaWithUnexpectedProvenance() {
        AuthorizationService service = service();
        Authentication authentication = Authentication.build(
                "subject-123", List.of("platform-super-admin"),
                Map.of("iss", "https://issuer.example", "mfa_assurance", "MFA_RECENT",
                        "mfa_assurance_source", "synthetic-test-only-other"));

        assertFalse(service.principal(authentication).mfaRecent());
    }

    private static AuthorizationService service() {
        return new AuthorizationService(noopDataSource(), SYNTHETIC_MFA_SOURCE);
    }

    private static DataSource noopDataSource() {
        Object statement = Proxy.newProxyInstance(
                AuthorizationServiceTest.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class},
                (proxy, method, args) -> method.getName().equals("executeUpdate") ? 1 : defaultValue(method.getReturnType()));
        Object connection = Proxy.newProxyInstance(
                AuthorizationServiceTest.class.getClassLoader(),
                new Class<?>[]{Connection.class},
                (proxy, method, args) -> method.getName().equals("prepareStatement") ? statement : defaultValue(method.getReturnType()));
        return (DataSource) Proxy.newProxyInstance(
                AuthorizationServiceTest.class.getClassLoader(),
                new Class<?>[]{DataSource.class},
                (proxy, method, args) -> method.getName().equals("getConnection") ? connection : defaultValue(method.getReturnType()));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == char.class) return '\0';
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0F;
        if (type == double.class) return 0D;
        return null;
    }
}
