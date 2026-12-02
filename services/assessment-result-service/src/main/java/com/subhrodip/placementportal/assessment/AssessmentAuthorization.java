package com.subhrodip.placementportal.assessment;

import io.micronaut.security.authentication.Authentication;

import java.util.Arrays;
import java.util.UUID;

final class AssessmentAuthorization {
    private AssessmentAuthorization() {
    }

    static void requireOperator(Authentication authentication, UUID institutionId, String reason) {
        requireRole(authentication, institutionId, reason, "institution-operator", "platform-super-admin");
    }

    static void requireAuthority(Authentication authentication, UUID institutionId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new AssessmentException(AssessmentError.CORRECTION_REQUIRES_REASON);
        }
        requireRole(authentication, institutionId, reason, "assessment-authority", "platform-super-admin");
    }

    static void requireWorkflowRole(Authentication authentication, UUID institutionId, String reason, String targetState) {
        switch (targetState) {
            case "REVIEWED" -> requireRole(authentication, institutionId, reason,
                    "institution-operator", "faculty", "platform-super-admin");
            case "MODERATED" -> requireRole(authentication, institutionId, reason,
                    "institution-operator", "assessment-moderator", "platform-super-admin");
            case "APPROVED" -> requireRole(authentication, institutionId, reason,
                    "institution-operator", "assessment-authority", "platform-super-admin");
            default -> throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
    }

    private static void requireRole(Authentication authentication, UUID institutionId, String reason,
                                    String... allowedRoles) {
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()
                || institutionId == null || !authentication.getRoles().stream().anyMatch(
                role -> Arrays.asList(allowedRoles).contains(role))) {
            throw new AssessmentException(AssessmentError.FORBIDDEN);
        }
        if (reason == null || reason.isBlank()) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
        Object claim = authentication.getAttributes().get("institution_id");
        if (claim == null || !institutionId.toString().equalsIgnoreCase(claim.toString())) {
            throw new AssessmentException(AssessmentError.FORBIDDEN);
        }
    }

    static void requireMfa(Authentication authentication) {
        Object assurance = authentication == null ? null : authentication.getAttributes().get("mfa_assurance");
        if (!"MFA_RECENT".equals(assurance)) {
            throw new AssessmentException(AssessmentError.FORBIDDEN);
        }
    }
}
