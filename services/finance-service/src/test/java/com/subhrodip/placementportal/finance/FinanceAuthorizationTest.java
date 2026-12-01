package com.subhrodip.placementportal.finance;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class FinanceAuthorizationTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID STUDENT = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private final FinanceAuthorization authorization = new FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed");

    @Test
    void institutionScopeAndTrustedPrincipalAreRequired() {
        assertThrows(FinanceException.class, () -> authorization.requireInstitution(null, INSTITUTION));
        assertThrows(FinanceException.class, () -> authorization.requireInstitution(actor(List.of()), null));
        for (String claim : List.of("iss", "sub", "aud", "institution_id")) {
            Map<String, Object> claims = claims();
            claims.remove(claim);
            assertThrows(FinanceException.class, () -> authorization.requireInstitution(
                    Authentication.build("subject", claims), INSTITUTION), claim);
            claims.put(claim, "untrusted");
            assertThrows(FinanceException.class, () -> authorization.requireInstitution(
                    Authentication.build("subject", claims), INSTITUTION), claim);
        }
        assertDoesNotThrow(() -> authorization.requireInstitution(actor(List.of()), INSTITUTION));
        Map<String, Object> claims = claims();
        claims.put("aud", List.of("another", "finance"));
        assertDoesNotThrow(() -> authorization.requireInstitution(Authentication.build("subject", claims), INSTITUTION));
    }

    @Test
    void operatorRequiresRoleExactMfaSourceAndReason() {
        assertDoesNotThrow(() -> authorization.requireOperator(actor(List.of("finance.operator")), INSTITUTION, "approval"));
        assertThrows(FinanceException.class, () -> authorization.requireOperator(actor(List.of()), INSTITUTION, "approval"));
        assertThrows(FinanceException.class, () -> authorization.requireOperator(actor(List.of("finance.operator")), INSTITUTION, " "));
        for (String claim : List.of("mfa_assurance", "mfa_assurance_source")) {
            Map<String, Object> claims = claims();
            claims.remove(claim);
            assertThrows(FinanceException.class, () -> authorization.requireOperator(
                    Authentication.build("subject", List.of("finance.operator"), claims), INSTITUTION, "approval"));
            claims.put(claim, "RECENT");
            assertThrows(FinanceException.class, () -> authorization.requireOperator(
                    Authentication.build("subject", List.of("finance.operator"), claims), INSTITUTION, "approval"));
        }
    }

    @Test
    void callbacksRequireDedicatedAdapterAuthority() {
        assertDoesNotThrow(() -> authorization.requireCallback(actor(List.of("finance.callback")), INSTITUTION));
        assertThrows(FinanceException.class, () -> authorization.requireCallback(actor(List.of("student")), INSTITUTION));
        Map<String, Object> claims = claims();
        claims.remove("payment_adapter");
        assertThrows(FinanceException.class, () -> authorization.requireCallback(
                Authentication.build("subject", List.of("finance.callback"), claims), INSTITUTION));
        claims.put("payment_adapter", "external");
        assertThrows(FinanceException.class, () -> authorization.requireCallback(
                Authentication.build("subject", List.of("finance.callback"), claims), INSTITUTION));
    }

    @Test
    void studentsCannotPayAnotherStudentsDemand() {
        assertDoesNotThrow(() -> authorization.requireStudentOwner(actor(List.of("student")), INSTITUTION, STUDENT));
        assertThrows(FinanceException.class, () -> authorization.requireStudentOwner(actor(List.of("student")), INSTITUTION, UUID.randomUUID()));
        assertThrows(FinanceException.class, () -> authorization.requireStudentOwner(actor(List.of("finance.operator")), INSTITUTION, STUDENT));
    }

    @Test
    void missingTrustConfigurationIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new FinanceAuthorization("", "finance", "authenticator-backed"));
        assertThrows(IllegalArgumentException.class, () -> new FinanceAuthorization("https://issuer.test", null, "authenticator-backed"));
        assertThrows(IllegalArgumentException.class, () -> new FinanceAuthorization("https://issuer.test", "finance", ""));
    }

    @Test
    void malformedIdentityAndMissingOwnershipFailClosed() {
        Authentication nameless = (Authentication) Proxy.newProxyInstance(Authentication.class.getClassLoader(),
                new Class<?>[]{Authentication.class}, (proxy, method, args) -> null);
        assertThrows(FinanceException.class, () -> authorization.requireInstitution(nameless, INSTITUTION));
        for (String name : List.of("", " ")) {
            assertThrows(FinanceException.class, () -> authorization.requireInstitution(
                    Authentication.build(name, claims()), INSTITUTION));
        }
        Map<String, Object> claims = claims();
        claims.put("aud", List.of("another"));
        assertThrows(FinanceException.class, () -> authorization.requireInstitution(
                Authentication.build("subject", claims), INSTITUTION));
        assertThrows(FinanceException.class, () -> authorization.requireOperator(
                actor(List.of("finance.operator")), INSTITUTION, null));
        assertThrows(FinanceException.class, () -> authorization.requireStudentOwner(
                actor(List.of("student")), INSTITUTION, null));
        assertThrows(IllegalArgumentException.class, () -> new FinanceAuthorization(null, "finance", "source"));
        assertThrows(IllegalArgumentException.class, () -> new FinanceAuthorization("issuer", " ", "source"));
        assertThrows(IllegalArgumentException.class, () -> new FinanceAuthorization("issuer", "finance", null));
    }

    private static Authentication actor(List<String> roles) {
        return Authentication.build("subject", roles, claims());
    }

    private static Map<String, Object> claims() {
        return new HashMap<>(Map.of("iss", "https://issuer.test", "sub", "subject", "aud", "finance",
                "institution_id", INSTITUTION.toString(), "mfa_assurance", "MFA_RECENT",
                "mfa_assurance_source", "authenticator-backed", "payment_adapter", "local", "student_id", STUDENT.toString()));
    }
}
