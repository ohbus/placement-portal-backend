package com.subhrodip.placementportal.communication

import io.micronaut.security.authentication.Authentication
import java.util.UUID

object NoticeAuthorization {
    @JvmStatic
    fun requireOperator(authentication: Authentication?, institutionId: UUID?, reason: String?, mfa: String?) {
        if (authentication == null || authentication.name.isNullOrBlank() || institutionId == null || reason.isNullOrBlank()
            || mfa != "MFA_RECENT"
        ) throw NoticeException(NoticeException.Code.FORBIDDEN)
        val claim = authentication.attributes["institution_id"]
        if (claim == null || !institutionId.toString().equals(claim.toString(), ignoreCase = true)) {
            throw NoticeException(NoticeException.Code.FORBIDDEN)
        }
        if (authentication.roles.none { it == "ROLE_OPERATOR" || it == "ROLE_PROVIDER_SUPER_ADMIN" ||
                it == "platform-super-admin" || it == "ROLE_PLATFORM_SUPER_ADMIN" }) {
            throw NoticeException(NoticeException.Code.FORBIDDEN)
        }
    }
}
