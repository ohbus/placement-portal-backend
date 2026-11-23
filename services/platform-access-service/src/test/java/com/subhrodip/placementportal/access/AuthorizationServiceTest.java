package com.subhrodip.placementportal.access;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthorizationServiceTest {
    @Test
    void mapsIssuerAndSubjectAndDoesNotUseEmailAsIdentity() {
        AuthorizationService service = new AuthorizationService(noopDataSource());
        Authentication authentication = Authentication.build(
                "subject-123",
                List.of("platform-super-admin"),
                Map.of("iss", "https://issuer.example/realms/hei", "email", "mutable@example.test", "mfa_assurance", "MFA_RECENT"));

        AuthorizationService.Principal principal = service.principal(authentication);

        assertEquals("https://issuer.example/realms/hei", principal.issuer());
        assertEquals("subject-123", principal.subject());
        assertTrue(principal.superAdmin());
        assertTrue(principal.mfaRecent());
    }

    @Test
    void requiresMfaForProviderAdministration() {
        AuthorizationService service = new AuthorizationService(noopDataSource());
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

    private static DataSource noopDataSource() {
        Object statement = Proxy.newProxyInstance(
                AuthorizationServiceTest.class.getClassLoader(),
                new Class<?>[]{java.sql.PreparedStatement.class},
                (proxy, method, args) -> method.getName().equals("executeUpdate") ? 1 : defaultValue(method.getReturnType()));
        Object connection = Proxy.newProxyInstance(
                AuthorizationServiceTest.class.getClassLoader(),
                new Class<?>[]{java.sql.Connection.class},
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
