package com.subhrodip.placementportal.assessment

import io.micronaut.security.authentication.Authentication
import java.util.Locale
import java.util.UUID

internal object AssessmentAuthorization {
    @JvmStatic
    fun requireOperator(authentication: Authentication?, institutionId: UUID?, reason: String?) =
        requireRole(authentication, institutionId, reason, "institution-operator", "platform-super-admin")

    @JvmStatic
    fun requireAuthority(authentication: Authentication?, institutionId: UUID?, reason: String?) {
        if (reason.isNullOrBlank()) throw AssessmentException(AssessmentError.CORRECTION_REQUIRES_REASON)
        requireRole(authentication, institutionId, reason, "assessment-authority", "platform-super-admin")
    }

    @JvmStatic
    fun requireWorkflowRole(authentication: Authentication?, institutionId: UUID?, reason: String?, targetState: String) {
        when (targetState) {
            "REVIEWED" -> requireRole(authentication, institutionId, reason, "institution-operator", "faculty", "platform-super-admin")
            "MODERATED" -> requireRole(authentication, institutionId, reason, "institution-operator", "assessment-moderator", "platform-super-admin")
            "APPROVED" -> requireRole(authentication, institutionId, reason, "institution-operator", "assessment-authority", "platform-super-admin")
            else -> throw AssessmentException(AssessmentError.INVALID_REQUEST)
        }
    }

    private fun requireRole(authentication: Authentication?, institutionId: UUID?, reason: String?, vararg allowedRoles: String) {
        if (authentication == null || authentication.name.isNullOrBlank() || institutionId == null ||
            allowedRoles.none { hasRole(authentication, it) }
        ) throw AssessmentException(AssessmentError.FORBIDDEN)
        if (reason.isNullOrBlank()) throw AssessmentException(AssessmentError.INVALID_REQUEST)
        if (authentication.attributes["institution_id"]?.toString()?.equals(institutionId.toString(), ignoreCase = true) != true) {
            throw AssessmentException(AssessmentError.FORBIDDEN)
        }
    }

    private fun hasRole(authentication: Authentication, role: String): Boolean {
        val prefixed = "ROLE_${role.uppercase(Locale.ROOT).replace('-', '_')}"
        if (authentication.roles.contains(role) || authentication.roles.contains(prefixed)) return true
        val realm = authentication.attributes["realm_access"] as? Map<*, *>
        val roles = realm?.get("roles") as? Collection<*>
        return roles?.any { it == role || it == prefixed } == true
    }

    @JvmStatic
    fun requireMfa(authentication: Authentication?) {
        if (authentication?.attributes?.get("mfa_assurance") != "MFA_RECENT") {
            throw AssessmentException(AssessmentError.FORBIDDEN)
        }
    }
}
