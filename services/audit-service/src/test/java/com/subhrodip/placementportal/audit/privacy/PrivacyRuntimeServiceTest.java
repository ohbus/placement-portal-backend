package com.subhrodip.placementportal.audit.privacy;

import io.micronaut.http.HttpStatus;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.List;
import java.util.Map;
import java.time.Clock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class PrivacyRuntimeServiceTest {
    @Test
    void selfServiceFailsClosedWithoutValidatedAuthentication() {
        PrivacyRuntimeService service = new PrivacyRuntimeService(null, Clock.systemUTC(), "configured-source");

        PrivacyRuntimeException exception = assertThrows(PrivacyRuntimeException.class, () -> service.submit(
                PrivacyOperations.RequestType.ACCESS,
                new PrivacyDtos.RequestCommand(UUID.randomUUID(), UUID.randomUUID()),
                "idempotency-key",
                null,
                UUID.randomUUID()));

        assertEquals(HttpStatus.UNAUTHORIZED, exception.status());
    }

    @Test
    void administratorOperationFailsClosedWithoutReasonOrMfa() {
        PrivacyRuntimeService service = new PrivacyRuntimeService(null, Clock.systemUTC(), "configured-source");

        PrivacyRuntimeException exception = assertThrows(PrivacyRuntimeException.class, () -> service.governance(
                "privacy-hold",
                new PrivacyDtos.GovernanceCommand(UUID.randomUUID(), Map.of()),
                null,
                "",
                "idempotency-key",
                UUID.randomUUID()));

        assertEquals(HttpStatus.UNAUTHORIZED, exception.status());
    }

    @Test
    void administratorRoleFailsClosedWithoutFreshMfa() {
        PrivacyRuntimeService service = new PrivacyRuntimeService(null, Clock.systemUTC(), "configured-source");

        Authentication adminWithoutMfa = Authentication.build("admin", List.of("platform-super-admin"),
                Map.of("iss", "https://issuer.example"));
        PrivacyRuntimeException exception = assertThrows(PrivacyRuntimeException.class, () -> service.governance(
                "privacy-holds",
                new PrivacyDtos.GovernanceCommand(UUID.randomUUID(), Map.of()),
                adminWithoutMfa,
                "review",
                "idempotency-key",
                UUID.randomUUID()));

        assertEquals(HttpStatus.FORBIDDEN, exception.status());
    }
}
