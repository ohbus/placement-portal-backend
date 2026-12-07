package com.subhrodip.placementportal.audit

import io.micronaut.security.authentication.Authentication
import java.util.UUID

object AuditAdminAuthorization {
    @JvmStatic
    fun canRead(
        authentication: Authentication?,
        scope: String?,
        institutionId: UUID?,
        reason: String?,
        expectedMfaSource: String? = null,
    ): Boolean {
        if (authentication == null || reason.isNullOrBlank() || !hasMfa(authentication, expectedMfaSource)) return false
        if (scope == "GLOBAL_PROVIDER") return hasPlatformRole(authentication)
        if (scope != "INSTITUTION" || institutionId == null) return false
        return hasPlatformRole(authentication) ||
            (institutionId == institution(authentication) && hasInstitutionAuditRole(authentication))
    }

    @JvmStatic
    fun institution(authentication: Authentication?): UUID? =
        authentication?.attributes?.get("institution_id")?.toString()?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    private fun hasMfa(authentication: Authentication, expectedMfaSource: String?): Boolean {
        if (expectedMfaSource.isNullOrBlank()) return false
        val source = authentication.attributes["mfa_assurance_source"]?.toString()
        if (source != expectedMfaSource) return false
        val assurance = authentication.attributes["mfa_assurance"]?.toString()
        return assurance.equals("recent", true) || assurance.equals("MFA_RECENT", true)
    }

    private fun hasPlatformRole(authentication: Authentication) =
        authentication.roles.contains("platform-super-admin") ||
            authentication.roles.contains("ROLE_PLATFORM_SUPER_ADMIN")

    private fun hasInstitutionAuditRole(authentication: Authentication) =
        authentication.roles.any {
            it == "audit-reader" ||
                it == "ROLE_AUDIT_READER" ||
                it == "institution-operator" ||
                it == "ROLE_OPERATOR"
        }
}
