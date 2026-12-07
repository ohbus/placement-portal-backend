package com.subhrodip.placementportal.academics

import io.micronaut.security.authentication.Authentication
import java.util.Locale
import java.util.UUID

object AcademicAuthorization {
    @JvmStatic fun requireInstitution(authentication: Authentication?, institutionId: UUID?, reason: String?) {
        requireFreshScope(authentication, institutionId)
        val auth = authentication!!
        val operator = listOf("institution-operator", "faculty", "academic-admin", "platform-super-admin").any { hasRole(auth, it) }
        if (!operator) throw AcademicException("ACADEMIC_ACCESS_DENIED", "required authority is missing")
        if ((hasRole(auth, "platform-super-admin") || hasRole(auth, "institution-operator")) && reason.isNullOrBlank()) throw AcademicException("ACADEMIC_REASON_REQUIRED", "access reason is required")
        if (hasRole(auth, "platform-super-admin") && auth.attributes["mfa_assurance"] != "MFA_RECENT") throw AcademicException("ACADEMIC_MFA_REQUIRED", "recent MFA assurance is required")
    }
    @JvmStatic fun requireRegistration(authentication: Authentication?, institutionId: UUID?, studentId: UUID?, reason: String?) {
        requireFreshScope(authentication, institutionId); val auth = authentication!!
        if (hasRole(auth, "student")) { if (studentId == null || studentId.toString() != auth.attributes["student_id"].toString()) throw AcademicException("ACADEMIC_SCOPE_DENIED", "student registration scope is invalid"); return }
        requireInstitution(auth, institutionId, reason)
    }
    private fun requireFreshScope(authentication: Authentication?, institutionId: UUID?) {
        if (authentication == null || institutionId == null || authentication.name.isNullOrBlank() || authentication.attributes["iss"]?.toString().isNullOrBlank()) throw AcademicException("ACADEMIC_ACCESS_DENIED", "authorization context is required")
        if (institutionId.toString() != authentication.attributes["institution_id"].toString()) throw AcademicException("ACADEMIC_SCOPE_DENIED", "institution scope is invalid")
        if (authentication.attributes["authorization_projection_fresh"].toString() != "true") throw AcademicException("ACADEMIC_ACCESS_DENIED", "authorization projection is stale")
    }
    @JvmStatic
    @JvmOverloads
    fun requireFaculty(authentication: Authentication?, institutionId: UUID?, facultySubject: String?, reason: String? = null) {
        requireInstitution(authentication, institutionId, reason)
        if (facultySubject == null || facultySubject != authentication!!.name) throw AcademicException("FACULTY_ASSIGNMENT_DENIED", "faculty assignment is invalid")
    }
    @JvmStatic fun requireCorrectionAuthority(authentication: Authentication?, institutionId: UUID?, reason: String?) { requireInstitution(authentication, institutionId, reason); if (!(hasRole(authentication!!, "institution-operator") || hasRole(authentication, "academic-admin") || hasRole(authentication, "platform-super-admin"))) throw AcademicException("ACADEMIC_ACCESS_DENIED", "attendance correction authority is required") }
    private fun hasRole(authentication: Authentication, role: String): Boolean { val normalized = "ROLE_" + role.uppercase(Locale.ROOT).replace('-', '_'); if (role in authentication.roles || normalized in authentication.roles) return true; val claims = authentication.attributes["realm_access"] as? Map<*, *> ?: return false; val values = claims["roles"]; return when (values) { is Collection<*> -> values.map { it.toString() }.any { it == role || it == normalized }; else -> values?.toString() == role || values?.toString() == normalized } }
}
