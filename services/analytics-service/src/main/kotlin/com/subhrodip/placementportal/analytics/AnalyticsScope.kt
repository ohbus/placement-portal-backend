package com.subhrodip.placementportal.analytics

import java.util.UUID

@JvmRecord
data class AnalyticsScope(
    val issuer: String?,
    val subject: String?,
    val institutionId: UUID?,
    val globalProvider: Boolean,
    val mfaAssurance: String?,
    val mfaAssuranceSource: String?,
    val reason: String?,
    val roles: Set<String>?,
) {
    constructor(subject: String?, institutionId: UUID?, globalProvider: Boolean, mfaAssurance: String?, reason: String?) :
        this("", subject, institutionId, globalProvider, mfaAssurance, "", reason, emptySet())

    fun permits(targetInstitution: UUID?): Boolean {
        if (targetInstitution == null || !trustedClaims()) return false
        if (!globalProvider) return institutionId != null && institutionId == targetInstitution
        return permitsGlobal()
    }

    fun permitsGlobal(): Boolean = globalProvider && trustedClaims() &&
        roles?.any(::providerRole) == true && !reason.isNullOrBlank()

    private fun trustedClaims(): Boolean = !subject.isNullOrBlank() && !issuer.isNullOrBlank() &&
        mfaAssurance == "MFA_RECENT" && !mfaAssuranceSource.isNullOrBlank()

    private fun providerRole(role: String): Boolean = role == "platform-super-admin" || role == "provider-super-admin"
}
