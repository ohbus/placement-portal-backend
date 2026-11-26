package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.ErrorDefinition;
import com.subhrodip.placementportal.errors.GovernedException;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ReplayAuthorizationTest {
    @Test
    void requiresAuthorizedOperatorMfaAndReason() {
        authorized().requireAuthorized();

        assertDenied(new ReplayAuthorization(null, true, true, "synthetic replay"), ErrorCatalog.ACCESS_DENIED);
        assertDenied(new ReplayAuthorization("synthetic-actor", false, true, "synthetic replay"), ErrorCatalog.MFA_REQUIRED);
        assertDenied(new ReplayAuthorization("synthetic-actor", true, false, "synthetic replay"), ErrorCatalog.MFA_REQUIRED);
        assertDenied(new ReplayAuthorization("synthetic-actor", true, true, " "), ErrorCatalog.REASON_REQUIRED);
    }

    @Test
    void requiresIssuerSubjectAndCorrelationForAudit() {
        authorized().requireAuditable();

        GovernedException exception = assertThrows(GovernedException.class,
                () -> new ReplayAuthorization("synthetic-actor", true, true, "synthetic replay")
                        .requireAuditable());
        assertEquals(ErrorCatalog.ACCESS_DENIED, exception.definition());
    }

    private static ReplayAuthorization authorized() {
        return new ReplayAuthorization("synthetic-actor", true, true, "synthetic replay",
                "https://synthetic-issuer", "synthetic-subject", UUID.randomUUID(),
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
    }

    private static void assertDenied(ReplayAuthorization authorization, ErrorDefinition expected) {
        GovernedException exception = assertThrows(GovernedException.class, authorization::requireAuthorized);
        assertEquals(expected, exception.definition());
    }
}
