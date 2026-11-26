package com.subhrodip.placementportal.access;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AuditSearchServiceTest {
    @Test
    void rejectsNonW3cTraceparentBeforeAuthorizationOrPersistence() {
        AuditSearchService service = new AuditSearchService(null, null);
        Authentication authentication = Authentication.build("subject-123", List.of(), Map.of());

        InstitutionService.InvalidRequestException exception = assertThrows(
                InstitutionService.InvalidRequestException.class,
                () -> service.search(authentication, 25, null,
                        "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", null, null,
                        null, null, null,
                        "01-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
                        null, null, "audit review", null, null));

        assertEquals(PlatformError.INVALID_REQUEST, exception.error());
    }
}
