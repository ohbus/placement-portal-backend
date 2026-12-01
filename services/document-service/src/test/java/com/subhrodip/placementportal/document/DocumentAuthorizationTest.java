package com.subhrodip.placementportal.document;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class DocumentAuthorizationTest {
    @Test
    void missingAuthenticationFailsClosed() {
        DocumentException exception = assertThrows(DocumentException.class,
                () -> DocumentService.authorize(null, UUID.randomUUID()));

        assertEquals(DocumentException.Code.FORBIDDEN, exception.code());
    }

    @Test
    void missingInstitutionClaimFailsClosed() {
        Authentication authentication = Authentication.build("subject", Map.of());

        DocumentException exception = assertThrows(DocumentException.class,
                () -> DocumentService.authorize(authentication, UUID.randomUUID()));

        assertEquals(DocumentException.Code.FORBIDDEN, exception.code());
    }

    @Test
    void blankPrincipalAndMissingInstitutionFailClosed() {
        Authentication blankPrincipal = Authentication.build("", Map.of("institution_id", UUID.randomUUID().toString()));
        assertEquals(DocumentException.Code.FORBIDDEN,
                assertThrows(DocumentException.class,
                        () -> DocumentService.authorize(blankPrincipal, UUID.randomUUID())).code());
        Authentication validPrincipal = Authentication.build("subject", Map.of("institution_id", UUID.randomUUID().toString()));
        assertEquals(DocumentException.Code.FORBIDDEN,
                assertThrows(DocumentException.class,
                        () -> DocumentService.authorize(validPrincipal, null)).code());
    }
}
