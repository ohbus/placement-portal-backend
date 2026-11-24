package com.subhrodip.placementportal.access;

final class AccessReasonValidator {
    private static final int MAX_LENGTH = 500;

    private AccessReasonValidator() {
    }

    static void requireValid(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new AuthorizationService.AccessDeniedException(PlatformError.ACCESS_REASON_REQUIRED);
        }
        if (reason.length() > MAX_LENGTH) {
            throw new AuthorizationService.AccessDeniedException(PlatformError.INVALID_REQUEST);
        }
    }
}
