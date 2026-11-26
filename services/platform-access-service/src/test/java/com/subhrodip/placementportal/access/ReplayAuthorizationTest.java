package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.ErrorDefinition;
import com.subhrodip.placementportal.errors.GovernedException;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.UUID;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReplayAuthorizationTest {
    @Test
    void requiresAuthorizedOperatorMfaAndReason() {
        authorized("synthetic replay").requireAuthorized();

        assertDenied(authentication("synthetic-actor", false, true), "synthetic replay", ErrorCatalog.MFA_REQUIRED);
        assertDenied(authentication("synthetic-actor", true, false), "synthetic replay", ErrorCatalog.MFA_REQUIRED);
        assertDenied(authentication("synthetic-actor", true, true), " ", ErrorCatalog.REASON_REQUIRED);
    }

    @Test
    void requiresIssuerSubjectAndCorrelationForAudit() {
        authorized("synthetic replay").requireAuditable();

        GovernedException exception = assertThrows(GovernedException.class,
                () -> new ReplayAuthorization(authentication("synthetic-actor", true, true), authorizationService(),
                        "synthetic replay", null, null)
                        .requireAuditable());
        assertEquals(ErrorCatalog.ACCESS_DENIED, exception.definition());
    }

    @Test
    void derivesIdentityAndAuthorizationFromValidatedContext() {
        ReplayAuthorization authorization = authorized("synthetic replay");

        assertEquals("synthetic-actor", authorization.actorId());
        assertEquals("synthetic-actor", authorization.subject());
        assertEquals("https://synthetic-issuer", authorization.issuer());
    }

    @Test
    void rejectsMissingIssuerBeforeReplayAuthorization() {
        Authentication authentication = Authentication.build("synthetic-actor", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "MFA_RECENT", "mfa_assurance_source", "synthetic-test-only"));

        assertThrows(AuthorizationService.AccessDeniedException.class,
                () -> new ReplayAuthorization(authentication, authorizationService(), "synthetic replay",
                        UUID.randomUUID(), null));
    }

    private static ReplayAuthorization authorized(String reason) {
        return new ReplayAuthorization(authentication("synthetic-actor", true, true), authorizationService(),
                reason, UUID.randomUUID(), "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
    }

    private static Authentication authentication(String subject, boolean superAdmin, boolean mfaRecent) {
        return Authentication.build(subject, superAdmin ? List.of("platform-super-admin") : List.of(),
                Map.of("iss", "https://synthetic-issuer",
                        "mfa_assurance", mfaRecent ? "MFA_RECENT" : "MFA_REQUIRED",
                        "mfa_assurance_source", "synthetic-test-only"));
    }

    private static AuthorizationService authorizationService() {
        DataSource dataSource = (DataSource) Proxy.newProxyInstance(
                ReplayAuthorizationTest.class.getClassLoader(), new Class<?>[]{DataSource.class},
                (proxy, method, arguments) -> method.getName().equals("getConnection")
                        ? connection() : defaultValue(method.getReturnType()));
        return new AuthorizationService(dataSource, "synthetic-test-only");
    }

    private static Connection connection() {
        PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(
                ReplayAuthorizationTest.class.getClassLoader(), new Class<?>[]{PreparedStatement.class},
                (proxy, method, arguments) -> method.getName().equals("executeUpdate")
                        ? 1 : defaultValue(method.getReturnType()));
        return (Connection) Proxy.newProxyInstance(
                ReplayAuthorizationTest.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, arguments) -> method.getName().equals("prepareStatement")
                        ? statement : defaultValue(method.getReturnType()));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        return null;
    }

    private static void assertDenied(Authentication authentication, String reason, ErrorDefinition expected) {
        ReplayAuthorization authorization = new ReplayAuthorization(authentication, authorizationService(), reason,
                UUID.randomUUID(), null);
        GovernedException exception = assertThrows(GovernedException.class, authorization::requireAuthorized);
        assertEquals(expected, exception.definition());
    }
}
