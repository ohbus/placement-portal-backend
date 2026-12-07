package com.subhrodip.placementportal.admissions

import io.micronaut.security.authentication.Authentication
import java.util.UUID

object AdmissionAuthorization {
    @JvmStatic
    fun requireSelfService(authentication: Authentication?, institutionId: UUID?, applicantReference: String) {
        val principal = principal(authentication)
        val auth = authentication!!
        val verified = "true" == auth.attributes["verified_self_service"]?.toString()
        val matchingInstitution = institutionId != null && institutionId.toString() == auth.attributes["institution_id"]?.toString()
        val matchingSubject = principal.subject == applicantReference || applicantReference == auth.attributes["applicant_reference"]?.toString()
        if (!verified || !matchingInstitution || !matchingSubject) throw AdmissionException(AdmissionError.ACCESS_DENIED)
    }

    @JvmStatic
    fun requireOperator(authentication: Authentication?, institutionId: UUID?, reason: String?) {
        val auth = authentication ?: throw AdmissionException(AdmissionError.ACCESS_DENIED)
        principal(auth)
        val roles = auth.roles
        val superAdmin = "platform-super-admin" in roles
        val operator = roles.any { it == "institution-operator" || it == "platform-super-admin" }
        if (!operator || institutionId == null) throw AdmissionException(AdmissionError.ACCESS_DENIED)
        if (!superAdmin && institutionId.toString() != auth.attributes["institution_id"]) throw AdmissionException(AdmissionError.ACCESS_DENIED)
        if (auth.attributes["authorization_projection_fresh"].toString() != "true") throw AdmissionException(AdmissionError.ACCESS_DENIED)
        if (superAdmin && reason.isNullOrBlank()) throw AdmissionException(AdmissionError.REASON_REQUIRED)
        if (superAdmin && auth.attributes["mfa_assurance"] != "MFA_RECENT") throw AdmissionException(AdmissionError.MFA_REQUIRED)
    }

    private fun principal(authentication: Authentication?): Principal {
        if (authentication == null || authentication.name.isNullOrBlank() || authentication.attributes["iss"]?.toString().isNullOrBlank()) throw AdmissionException(AdmissionError.ACCESS_DENIED)
        return Principal(authentication.attributes["iss"].toString(), authentication.name)
    }

    private data class Principal(val issuer: String, val subject: String)
}
