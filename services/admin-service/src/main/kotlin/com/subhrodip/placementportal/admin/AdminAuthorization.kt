package com.subhrodip.placementportal.admin

import io.micronaut.context.annotation.Value
import io.micronaut.context.env.Environment
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.util.UUID

@Singleton
class AdminAuthorization internal constructor(source: String, local: Boolean) {
    private val mfaAssuranceSource: String =
        if (source == "authenticator-backed" || (local && source == "synthetic-test-only")) source else ""

    constructor() : this("", false)

    @Inject
    constructor(
        @Value("\${placementportal.security.mfa-assurance-source}") source: String,
        environment: Environment
    ) : this(source, environment.activeNames.contains("local"))

    internal constructor(source: String) : this(source, false)

    fun canRead(authentication: Authentication?, institutionId: UUID?, reason: String?): Boolean {
        if (authentication == null || !hasProviderRole(authentication)) return false
        if (institutionId == null) return hasRole(authentication, "platform-super-admin") &&
            !reason.isNullOrBlank() && hasMfa(authentication)
        val claim = authentication.attributes["institution_id"]?.toString().orEmpty()
        val global = hasRole(authentication, "platform-super-admin")
        return if (global) !reason.isNullOrBlank() && hasMfa(authentication)
        else institutionId.toString() == claim
    }

    internal fun mfaAssurance(authentication: Authentication?): String =
        if (authentication != null && hasMfa(authentication)) "MFA_RECENT" else "MFA_REQUIRED"

    fun visibleScope(authentication: Authentication?, institutionId: UUID?): String {
        if (authentication == null || !hasProviderRole(authentication)) return "DENIED"
        if (institutionId == null) return if (hasRole(authentication, "platform-super-admin")) "GLOBAL_PROVIDER" else "DENIED"
        val claim = authentication.attributes["institution_id"]?.toString().orEmpty()
        return if (institutionId.toString() == claim || hasRole(authentication, "platform-super-admin")) institutionId.toString() else "DENIED"
    }

    fun canReplay(authentication: Authentication?, reason: String?, idempotencyKey: String?): Boolean =
        canReplay(authentication, reason, idempotencyKey, "GLOBAL_PROVIDER", null)

    fun canReplay(authentication: Authentication?, reason: String?, idempotencyKey: String?, scope: String?, institutionId: UUID?): Boolean {
        if (authentication == null || !validIdentity(authentication) ||
            authentication.attributes["mfa_assurance"]?.toString() != "MFA_RECENT" ||
            mfaAssuranceSource.isBlank() || mfaAssuranceSource != authentication.attributes["mfa_assurance_source"] ||
            reason.isNullOrBlank() || reason.length > 500 || idempotencyKey.isNullOrBlank() ||
            idempotencyKey.length !in 8..128) return false
        if (scope == "GLOBAL_PROVIDER") return institutionId == null && hasRole(authentication, "platform-super-admin")
        if (scope != "INSTITUTION" || institutionId == null || !hasProviderRole(authentication)) return false
        return institutionId.toString() == authentication.attributes["institution_id"]?.toString()
    }

    private fun validIdentity(authentication: Authentication): Boolean {
        val issuer = authentication.attributes["iss"] as? String ?: return false
        return issuer.isNotBlank() && issuer.length <= 500 && authentication.name.isNotBlank() && authentication.name.length <= 500
    }

    private fun hasProviderRole(authentication: Authentication) = hasRole(authentication, "platform-super-admin") || hasRole(authentication, "institution-operator")

    private fun hasRole(authentication: Authentication, expected: String): Boolean = authentication.roles.any {
        it == expected || (expected == "platform-super-admin" && it == "ROLE_PLATFORM_SUPER_ADMIN") ||
            (expected == "institution-operator" && it == "ROLE_INSTITUTION_OPERATOR")
    }

    private fun hasMfa(authentication: Authentication): Boolean {
        val assurance = authentication.attributes["mfa_assurance"]?.toString().orEmpty()
        return mfaAssuranceSource.isNotBlank() &&
            mfaAssuranceSource == authentication.attributes["mfa_assurance_source"] &&
            (assurance.equals("recent", true) || assurance.equals("MFA_RECENT", true))
    }
}
