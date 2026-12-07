package com.subhrodip.placementportal.access

internal object AccessReasonValidator {
    private const val MAX_LENGTH = 500

    @JvmStatic
    fun requireValid(reason: String?) {
        if (reason.isNullOrBlank()) {
            throw AuthorizationService.AccessDeniedException(PlatformError.ACCESS_REASON_REQUIRED)
        }
        if (reason.length > MAX_LENGTH) {
            throw AuthorizationService.AccessDeniedException(PlatformError.INVALID_REQUEST)
        }
    }
}
