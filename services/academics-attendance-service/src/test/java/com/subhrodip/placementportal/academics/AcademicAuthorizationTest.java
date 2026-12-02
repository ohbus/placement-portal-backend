package com.subhrodip.placementportal.academics;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AcademicAuthorizationTest {
    private static final UUID INSTITUTION = UUID.randomUUID();

    @Test
    void acceptsFreshInstitutionFacultyScope() {
        assertDoesNotThrow(() -> AcademicAuthorization.requireFaculty(valid("faculty", "faculty"), INSTITUTION, "faculty"));
    }

    @Test
    void acceptsMicronautRolePrefixedAuthority() {
        Authentication authentication = Authentication.build("admin", List.of("ROLE_PLATFORM_SUPER_ADMIN"),
                Map.of("iss", "issuer", "institution_id", INSTITUTION.toString(),
                        "authorization_projection_fresh", "true", "mfa_assurance", "MFA_RECENT"));
        assertDoesNotThrow(() -> AcademicAuthorization.requireInstitution(authentication, INSTITUTION, "journey"));
    }

    @Test
    void extractsKeycloakRealmAccessRolesWhenMicronautRoleListIsEmpty() {
        Map<String, Object> attributes = new HashMap<>(Map.of("iss", "issuer", "institution_id",
                INSTITUTION.toString(), "authorization_projection_fresh", "true", "mfa_assurance", "MFA_RECENT",
                "realm_access", Map.of("roles", List.of("platform-super-admin"))));
        Authentication authentication = Authentication.build("admin", List.of(), attributes);
        assertDoesNotThrow(() -> AcademicAuthorization.requireInstitution(authentication, INSTITUTION, "journey"));

        attributes.put("realm_access", Map.of("roles", List.of("ROLE_PLATFORM_SUPER_ADMIN")));
        assertDoesNotThrow(() -> AcademicAuthorization.requireInstitution(Authentication.build("admin", List.of(), attributes),
                INSTITUTION, "journey"));

        attributes.put("realm_access", Map.of("roles", List.of("unrelated-role")));
        assertThrows(AcademicException.class,
                () -> AcademicAuthorization.requireInstitution(Authentication.build("admin", List.of(), attributes),
                        INSTITUTION, "journey"));

        attributes.put("realm_access", Map.of("roles", "platform-super-admin"));
        assertDoesNotThrow(() -> AcademicAuthorization.requireInstitution(Authentication.build("admin", List.of(), attributes),
                INSTITUTION, "journey"));
        attributes.put("realm_access", Map.of("roles", "ROLE_PLATFORM_SUPER_ADMIN"));
        assertDoesNotThrow(() -> AcademicAuthorization.requireInstitution(Authentication.build("admin", List.of(), attributes),
                INSTITUTION, "journey"));
        attributes.put("realm_access", Map.of());
        assertThrows(AcademicException.class,
                () -> AcademicAuthorization.requireInstitution(Authentication.build("admin", List.of(), attributes),
                        INSTITUTION, "journey"));
    }

    @Test
    void allowsOnlyTheScopedStudentToRegister() {
        UUID student = UUID.randomUUID();
        Map<String, Object> attributes = new HashMap<>(Map.of("iss", "issuer", "institution_id",
                INSTITUTION.toString(), "authorization_projection_fresh", "true", "student_id", student.toString()));
        Authentication actor = Authentication.build("student-subject", List.of("student"), attributes);
        assertDoesNotThrow(() -> AcademicAuthorization.requireRegistration(actor, INSTITUTION, student, null));
        assertDoesNotThrow(() -> AcademicAuthorization.requireRegistration(valid("operator", "institution-operator"),
                INSTITUTION, student, "registration"));
        assertEquals("ACADEMIC_SCOPE_DENIED", assertThrows(AcademicException.class,
                () -> AcademicAuthorization.requireRegistration(actor, INSTITUTION, UUID.randomUUID(), null)).code());
        assertEquals("ACADEMIC_SCOPE_DENIED", assertThrows(AcademicException.class,
                () -> AcademicAuthorization.requireRegistration(actor, INSTITUTION, null, null)).code());
        attributes.remove("student_id");
        assertEquals("ACADEMIC_SCOPE_DENIED", assertThrows(AcademicException.class,
                () -> AcademicAuthorization.requireRegistration(Authentication.build("student-subject", List.of("student"), attributes), INSTITUTION, student, null)).code());
    }

    @Test
    void rejectsMissingIssuerAndStaleProjection() {
        AcademicException missingIssuer = assertThrows(AcademicException.class,
                () -> AcademicAuthorization.requireInstitution(Authentication.build("operator",
                        List.of("institution-operator"), Map.of("institution_id", INSTITUTION.toString(),
                                "authorization_projection_fresh", "true")), INSTITUTION, "maintenance"));
        assertEquals("ACADEMIC_ACCESS_DENIED", missingIssuer.code());

        AcademicException stale = assertThrows(AcademicException.class,
                () -> AcademicAuthorization.requireInstitution(Authentication.build("operator",
                        List.of("institution-operator"), Map.of("iss", "issuer", "institution_id", INSTITUTION.toString())),
                        INSTITUTION, "maintenance"));
        assertEquals("ACADEMIC_ACCESS_DENIED", stale.code());
    }

    @Test
    void rejectsCrossInstitutionAndUnauthorizedCorrection() {
        AcademicException scope = assertThrows(AcademicException.class,
                () -> AcademicAuthorization.requireInstitution(valid("operator", "institution-operator"), UUID.randomUUID(), "audit"));
        assertEquals("ACADEMIC_SCOPE_DENIED", scope.code());
        AcademicException correction = assertThrows(AcademicException.class,
                () -> AcademicAuthorization.requireCorrectionAuthority(valid("faculty", "faculty"), INSTITUTION, "correction"));
        assertEquals("ACADEMIC_ACCESS_DENIED", correction.code());
    }

    @Test
    void rejectsEveryMissingIdentityScopeAndReasonBoundary() {
        assertThrows(AcademicException.class, () -> AcademicAuthorization.requireInstitution(null, INSTITUTION, "audit"));
        assertThrows(AcademicException.class, () -> AcademicAuthorization.requireInstitution(valid("operator", "institution-operator"), null, "audit"));
        for (String subject : List.of("", " ")) {
            assertThrows(AcademicException.class, () -> AcademicAuthorization.requireInstitution(valid(subject, "faculty"), INSTITUTION, "audit"));
        }
        assertThrows(AcademicException.class, () -> AcademicAuthorization.requireInstitution(valid(null, "faculty"), INSTITUTION, "audit"));
        Map<String, Object> attributes = new HashMap<>(Map.of("iss", "issuer", "institution_id", INSTITUTION.toString(), "authorization_projection_fresh", "true"));
        attributes.put("iss", " ");
        assertThrows(AcademicException.class, () -> AcademicAuthorization.requireInstitution(Authentication.build("faculty", List.of("faculty"), attributes), INSTITUTION, "audit"));
        attributes.put("iss", "issuer"); attributes.remove("institution_id");
        assertThrows(AcademicException.class, () -> AcademicAuthorization.requireInstitution(Authentication.build("faculty", List.of("faculty"), attributes), INSTITUTION, "audit"));
        for (String reason : new String[]{null, " "}) {
            assertThrows(AcademicException.class, () -> AcademicAuthorization.requireInstitution(valid("operator", "institution-operator"), INSTITUTION, reason));
        }
        assertThrows(AcademicException.class, () -> AcademicAuthorization.requireFaculty(valid("faculty", "faculty"), INSTITUTION, null));
        assertThrows(AcademicException.class, () -> AcademicAuthorization.requireFaculty(valid("faculty", "faculty"), INSTITUTION, "other"));
        assertDoesNotThrow(() -> AcademicAuthorization.requireInstitution(valid("admin", "academic-admin"), INSTITUTION, null));
        assertDoesNotThrow(() -> AcademicAuthorization.requireCorrectionAuthority(valid("admin", "academic-admin"), INSTITUTION, "audit"));
        assertThrows(AcademicException.class, () -> AcademicAuthorization.requireInstitution(valid("student", "student"), INSTITUTION, "audit"));
    }

    @Test
    void platformAuthorityRequiresReasonAndRecentMfa() {
        Authentication admin = valid("admin", "platform-super-admin");
        assertThrows(AcademicException.class, () -> AcademicAuthorization.requireInstitution(admin, INSTITUTION, null));
        assertThrows(AcademicException.class, () -> AcademicAuthorization.requireInstitution(admin, INSTITUTION, " "));
        assertEquals("ACADEMIC_MFA_REQUIRED", assertThrows(AcademicException.class,
                () -> AcademicAuthorization.requireInstitution(admin, INSTITUTION, "audit")).code());
        var attributes = new HashMap<String, Object>(admin.getAttributes());
        attributes.put("mfa_assurance", "MFA_RECENT");
        Authentication assured = Authentication.build("admin", List.of("platform-super-admin"), attributes);
        assertDoesNotThrow(() -> AcademicAuthorization.requireCorrectionAuthority(assured, INSTITUTION, "audit"));
    }

    private static Authentication valid(String subject, String role) {
        return Authentication.build(subject, List.of(role), Map.of("iss", "issuer", "institution_id",
                INSTITUTION.toString(), "authorization_projection_fresh", "true"));
    }
}
