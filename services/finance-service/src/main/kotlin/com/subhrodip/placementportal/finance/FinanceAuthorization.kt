package com.subhrodip.placementportal.finance

import io.micronaut.context.annotation.Value
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import java.util.Locale
import java.util.UUID

@Singleton
internal class FinanceAuthorization(
    @Value("\${MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_ISSUER}") issuer: String?,
    @Value("\${MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_AUDIENCE}") audience: String?,
    @Value("\${MFA_ASSURANCE_SOURCE}") mfaSource: String?,
) {
    private val issuer = issuer?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException("Finance identity trust configuration is required")
    private val audience = audience?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException("Finance identity trust configuration is required")
    private val mfaSource = mfaSource?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException("Finance identity trust configuration is required")

    fun requireInstitution(authentication: Authentication?, institutionId: UUID?) {
        if (authentication == null || authentication.name.isNullOrBlank() || institutionId == null) {
            throw FinanceException(FinanceError.FORBIDDEN)
        }
        val claims = authentication.attributes
        val audiences = claims["aud"]
        if (claims["iss"] != issuer || claims["sub"] != authentication.name ||
            !(audience == audiences || audiences is Collection<*> && audiences.contains(audience)) ||
            claims["institution_id"] != institutionId.toString()
        ) throw FinanceException(FinanceError.FORBIDDEN)
    }

    fun requireOperator(authentication: Authentication?, institutionId: UUID?, reason: String?) {
        requireInstitution(authentication, institutionId)
        if (reason.isNullOrBlank() || !hasRole(authentication!!, "finance.operator") ||
            authentication.attributes["mfa_assurance"] != "MFA_RECENT" ||
            authentication.attributes["mfa_assurance_source"] != mfaSource
        ) throw FinanceException(FinanceError.FORBIDDEN)
    }

    fun requireCallback(authentication: Authentication?, institutionId: UUID?) {
        requireInstitution(authentication, institutionId)
        if (!hasRole(authentication!!, "finance.callback") || authentication.attributes["payment_adapter"] != "local") {
            throw FinanceException(FinanceError.FORBIDDEN)
        }
    }

    fun requireStudentOwner(authentication: Authentication?, institutionId: UUID?, studentId: UUID?) {
        requireInstitution(authentication, institutionId)
        if (studentId == null || !hasRole(authentication!!, "student") ||
            authentication.attributes["student_id"] != studentId.toString()
        ) throw FinanceException(FinanceError.FORBIDDEN)
    }

    fun requirePaymentActor(authentication: Authentication?, institutionId: UUID?, studentId: UUID?, reason: String?) {
        requireInstitution(authentication, institutionId)
        if (hasRole(authentication!!, "student")) {
            requireStudentOwner(authentication, institutionId, studentId)
            return
        }
        if (reason.isNullOrBlank() || !hasRole(authentication, "finance.operator") ||
            authentication.attributes["mfa_assurance"] != "MFA_RECENT" ||
            authentication.attributes["mfa_assurance_source"] != mfaSource
        ) throw FinanceException(FinanceError.FORBIDDEN)
    }

    private fun hasRole(authentication: Authentication, role: String): Boolean {
        val normalized = "ROLE_${role.uppercase(Locale.ROOT).replace('-', '_').replace('.', '_')}"
        if (authentication.roles.contains(role) || authentication.roles.contains(normalized)) return true
        if (containsRole(authentication.attributes["roles"], role, normalized)) return true
        val realmAccess = authentication.attributes["realm_access"]
        return realmAccess is Map<*, *> && containsRole(realmAccess["roles"], role, normalized)
    }

    private fun containsRole(value: Any?, role: String, normalized: String): Boolean = when (value) {
        is Collection<*> -> value.any { it.toString() == role || it.toString() == normalized }
        null -> false
        else -> value.toString() == role || value.toString() == normalized
    }
}
