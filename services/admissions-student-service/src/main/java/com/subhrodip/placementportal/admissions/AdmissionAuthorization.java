package com.subhrodip.placementportal.admissions;

import io.micronaut.security.authentication.Authentication;

import java.util.UUID;

final class AdmissionAuthorization {
    private AdmissionAuthorization() {
    }

    static void requireSelfService(Authentication authentication, UUID institutionId, String applicantReference) {
        Principal principal = principal(authentication);
        boolean verified = "true".equals(String.valueOf(authentication.getAttributes().get("verified_self_service")));
        boolean matchingSubject = principal.subject().equals(applicantReference)
                || principal.subject().equals(String.valueOf(authentication.getAttributes().get("applicant_reference")));
        if (!verified || !matchingSubject || institutionId == null) {
            throw new AdmissionException(AdmissionError.ACCESS_DENIED);
        }
    }

    static void requireOperator(Authentication authentication, UUID institutionId, String reason) {
        Principal principal = principal(authentication);
        boolean superAdmin = authentication.getRoles().contains("platform-super-admin");
        boolean operator = authentication.getRoles().stream().anyMatch(role ->
                role.equals("institution-operator") || role.equals("platform-super-admin"));
        if (!operator || institutionId == null) {
            throw new AdmissionException(AdmissionError.ACCESS_DENIED);
        }
        if (!superAdmin && !institutionId.toString().equals(authentication.getAttributes().get("institution_id"))) {
            throw new AdmissionException(AdmissionError.ACCESS_DENIED);
        }
        if (!"true".equals(String.valueOf(authentication.getAttributes().get("authorization_projection_fresh")))) {
            throw new AdmissionException(AdmissionError.ACCESS_DENIED);
        }
        if (superAdmin
                && (reason == null || reason.isBlank())) {
            throw new AdmissionException(AdmissionError.REASON_REQUIRED);
        }
        if (superAdmin
                && !"MFA_RECENT".equals(authentication.getAttributes().get("mfa_assurance"))) {
            throw new AdmissionException(AdmissionError.MFA_REQUIRED);
        }
    }

    private static Principal principal(Authentication authentication) {
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()
                || authentication.getAttributes().get("iss") == null
                || String.valueOf(authentication.getAttributes().get("iss")).isBlank()) {
            throw new AdmissionException(AdmissionError.ACCESS_DENIED);
        }
        return new Principal(String.valueOf(authentication.getAttributes().get("iss")), authentication.getName());
    }

    private record Principal(String issuer, String subject) {
    }
}
