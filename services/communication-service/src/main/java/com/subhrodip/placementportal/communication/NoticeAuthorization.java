package com.subhrodip.placementportal.communication;

import io.micronaut.security.authentication.Authentication;

import java.util.UUID;

final class NoticeAuthorization {
    private NoticeAuthorization() {
    }

    static void requireOperator(Authentication authentication, UUID institutionId, String reason, String mfa) {
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()
                || institutionId == null || reason == null || reason.isBlank() || mfa == null
                || !"MFA_RECENT".equals(mfa)) {
            throw new NoticeException(NoticeException.Code.FORBIDDEN);
        }
        Object claim = authentication.getAttributes().get("institution_id");
        if (claim == null || !institutionId.toString().equalsIgnoreCase(claim.toString())) {
            throw new NoticeException(NoticeException.Code.FORBIDDEN);
        }
        boolean operator = authentication.getRoles().contains("ROLE_OPERATOR")
                || authentication.getRoles().contains("ROLE_PROVIDER_SUPER_ADMIN");
        if (!operator) {
            throw new NoticeException(NoticeException.Code.FORBIDDEN);
        }
    }
}
