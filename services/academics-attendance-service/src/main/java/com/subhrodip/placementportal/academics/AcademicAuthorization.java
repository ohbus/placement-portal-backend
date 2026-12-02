package com.subhrodip.placementportal.academics;

import io.micronaut.security.authentication.Authentication;

import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

final class AcademicAuthorization {
    private AcademicAuthorization() {
    }

    static void requireInstitution(Authentication authentication, UUID institutionId, String reason) {
        requireFreshScope(authentication, institutionId);
        boolean operator = hasRole(authentication, "institution-operator") || hasRole(authentication, "faculty")
                || hasRole(authentication, "academic-admin") || hasRole(authentication, "platform-super-admin");
        if (!operator) {
            throw new AcademicException("ACADEMIC_ACCESS_DENIED", "required authority is missing");
        }
        if ((hasRole(authentication, "platform-super-admin")
                || hasRole(authentication, "institution-operator"))
                && (reason == null || reason.isBlank())) {
            throw new AcademicException("ACADEMIC_REASON_REQUIRED", "access reason is required");
        }
        if (hasRole(authentication, "platform-super-admin")
                && !"MFA_RECENT".equals(authentication.getAttributes().get("mfa_assurance"))) {
            throw new AcademicException("ACADEMIC_MFA_REQUIRED", "recent MFA assurance is required");
        }
    }

    static void requireRegistration(Authentication authentication, UUID institutionId, UUID studentId, String reason) {
        requireFreshScope(authentication, institutionId);
        if (hasRole(authentication, "student")) {
            Object claim = authentication.getAttributes().get("student_id");
            if (studentId == null || claim == null || !studentId.toString().equals(claim.toString())) {
                throw new AcademicException("ACADEMIC_SCOPE_DENIED", "student registration scope is invalid");
            }
            return;
        }
        requireInstitution(authentication, institutionId, reason);
    }

    private static void requireFreshScope(Authentication authentication, UUID institutionId) {
        if (authentication == null || institutionId == null || authentication.getName() == null
                || authentication.getName().isBlank()
                || authentication.getAttributes().get("iss") == null
                || String.valueOf(authentication.getAttributes().get("iss")).isBlank()) {
            throw new AcademicException("ACADEMIC_ACCESS_DENIED", "authorization context is required");
        }
        Object claim = authentication.getAttributes().get("institution_id");
        if (claim == null || !institutionId.toString().equals(claim.toString())) {
            throw new AcademicException("ACADEMIC_SCOPE_DENIED", "institution scope is invalid");
        }
        if (!"true".equals(String.valueOf(authentication.getAttributes().get("authorization_projection_fresh")))) {
            throw new AcademicException("ACADEMIC_ACCESS_DENIED", "authorization projection is stale");
        }
    }

    static void requireFaculty(Authentication authentication, UUID institutionId, String facultySubject) {
        requireInstitution(authentication, institutionId, "faculty attendance");
        if (facultySubject == null || !facultySubject.equals(authentication.getName())) {
            throw new AcademicException("FACULTY_ASSIGNMENT_DENIED", "faculty assignment is invalid");
        }
    }

    static void requireCorrectionAuthority(Authentication authentication, UUID institutionId, String reason) {
        requireInstitution(authentication, institutionId, reason);
        boolean allowed = hasRole(authentication, "institution-operator") || hasRole(authentication, "academic-admin")
                || hasRole(authentication, "platform-super-admin");
        if (!allowed) {
            throw new AcademicException("ACADEMIC_ACCESS_DENIED", "attendance correction authority is required");
        }
    }

    private static boolean hasRole(Authentication authentication, String role) {
        String normalized = "ROLE_" + role.toUpperCase(Locale.ROOT).replace('-', '_');
        if (authentication.getRoles().contains(role) || authentication.getRoles().contains(normalized)) return true;
        Object realmAccess = authentication.getAttributes().get("realm_access");
        if (!(realmAccess instanceof Map<?, ?> claims)) return false;
        Object claimRoles = claims.get("roles");
        if (claimRoles instanceof Collection<?> values) {
            return values.stream().map(String::valueOf).anyMatch(value -> value.equals(role) || value.equals(normalized));
        }
        return claimRoles != null && (claimRoles.toString().equals(role) || claimRoles.toString().equals(normalized));
    }
}
