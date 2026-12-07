package com.subhrodip.placementportal.audit

import io.micronaut.security.authentication.Authentication
import java.util.UUID

object AuditAccessAuthorization {
    @JvmStatic
    fun institution(authentication: Authentication?): UUID? {
        if (authentication?.name.isNullOrBlank()) return null
        return authentication.attributes["institution_id"]?.toString()?.let { runCatching { UUID.fromString(it) }.getOrNull() }
    }
    @JvmStatic
    fun canRead(authentication: Authentication?, reason: String?): Boolean =
        authentication != null &&
            institution(authentication) != null &&
            !reason.isNullOrBlank() &&
            authentication.roles.any(::isAuditReader)
    private fun isAuditReader(role: String) = role == "audit-reader" || role == "ROLE_AUDIT_READER" || role == "institution-operator" || role == "ROLE_OPERATOR"
}
