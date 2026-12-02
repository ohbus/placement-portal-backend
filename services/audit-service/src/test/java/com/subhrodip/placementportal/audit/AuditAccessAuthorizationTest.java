package com.subhrodip.placementportal.audit;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class AuditAccessAuthorizationTest {
    private static final UUID INSTITUTION = UUID.randomUUID();

    @Test
    void requiresAnInstitutionScopedAuditReaderAndReason() {
        Authentication operator = Authentication.build("operator", List.of("audit-reader"),
                Map.of("institution_id", INSTITUTION.toString()));

        assertEquals(INSTITUTION, AuditAccessAuthorization.institution(operator));
        assertTrue(AuditAccessAuthorization.canRead(operator, "investigate access"));
        assertFalse(AuditAccessAuthorization.canRead(operator, " "));
        assertFalse(AuditAccessAuthorization.canRead(Authentication.build("student", List.of(),
                Map.of("institution_id", INSTITUTION.toString())), "investigate access"));
        assertNull(AuditAccessAuthorization.institution(Authentication.build("operator", List.of("audit-reader"),
                Map.of("institution_id", "not-a-uuid"))));
        assertFalse(AuditAccessAuthorization.canRead(null, "investigate access"));
        assertNull(AuditAccessAuthorization.institution(null));
        assertNull(AuditAccessAuthorization.institution(Authentication.build("", List.of("audit-reader"),
                Map.of("institution_id", INSTITUTION.toString()))));
        assertNull(AuditAccessAuthorization.institution(Authentication.build(null, List.of("audit-reader"),
                Map.of("institution_id", INSTITUTION.toString()))));
        assertNull(AuditAccessAuthorization.institution(Authentication.build("operator", List.of("audit-reader"),
                Map.of())));
        assertFalse(AuditAccessAuthorization.canRead(Authentication.build("operator", List.of("audit-reader"),
                Map.of("institution_id", INSTITUTION.toString())), null));
        assertTrue(AuditAccessAuthorization.canRead(Authentication.build("operator", List.of("ROLE_AUDIT_READER"),
                Map.of("institution_id", INSTITUTION.toString())), "review"));
        assertTrue(AuditAccessAuthorization.canRead(Authentication.build("operator", List.of("institution-operator"),
                Map.of("institution_id", INSTITUTION.toString())), "review"));
        assertTrue(AuditAccessAuthorization.canRead(Authentication.build("operator", List.of("ROLE_OPERATOR"),
                Map.of("institution_id", INSTITUTION.toString())), "review"));
        assertFalse(AuditAccessAuthorization.canRead(Authentication.build("operator", Arrays.asList((String) null),
                Map.of("institution_id", INSTITUTION.toString())), "review"));
    }
}
