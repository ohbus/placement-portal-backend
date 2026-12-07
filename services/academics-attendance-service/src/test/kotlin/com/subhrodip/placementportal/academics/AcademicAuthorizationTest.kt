package com.subhrodip.placementportal.academics

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.UUID

class AcademicAuthorizationTest {
    @Test
    fun acceptsFreshInstitutionFacultyScope() {
        assertDoesNotThrow { AcademicAuthorization.requireFaculty(valid("faculty", "faculty"), INSTITUTION, "faculty") }
    }

    @Test
    fun acceptsMicronautRolePrefixedAuthority() {
        val authentication = Authentication.build(
            "admin",
            listOf("ROLE_PLATFORM_SUPER_ADMIN"),
            mapOf(
                "iss" to "issuer",
                "institution_id" to INSTITUTION.toString(),
                "authorization_projection_fresh" to "true",
                "mfa_assurance" to "MFA_RECENT",
            ),
        )
        assertDoesNotThrow { AcademicAuthorization.requireInstitution(authentication, INSTITUTION, "journey") }
    }

    @Test
    fun extractsKeycloakRealmAccessRolesWhenMicronautRoleListIsEmpty() {
        val attributes = hashMapOf<String, Any>(
            "iss" to "issuer",
            "institution_id" to INSTITUTION.toString(),
            "authorization_projection_fresh" to "true",
            "mfa_assurance" to "MFA_RECENT",
            "realm_access" to mapOf("roles" to listOf("platform-super-admin")),
        )
        val authentication = Authentication.build("admin", emptyList(), attributes)
        assertDoesNotThrow { AcademicAuthorization.requireInstitution(authentication, INSTITUTION, "journey") }

        attributes["realm_access"] = mapOf("roles" to listOf("ROLE_PLATFORM_SUPER_ADMIN"))
        assertDoesNotThrow { AcademicAuthorization.requireInstitution(Authentication.build("admin", emptyList(), attributes), INSTITUTION, "journey") }

        attributes["realm_access"] = mapOf("roles" to listOf("unrelated-role"))
        assertThrows(AcademicException::class.java) {
            AcademicAuthorization.requireInstitution(Authentication.build("admin", emptyList(), attributes), INSTITUTION, "journey")
        }

        attributes["realm_access"] = mapOf("roles" to "platform-super-admin")
        assertDoesNotThrow { AcademicAuthorization.requireInstitution(Authentication.build("admin", emptyList(), attributes), INSTITUTION, "journey") }
        attributes["realm_access"] = mapOf("roles" to "ROLE_PLATFORM_SUPER_ADMIN")
        assertDoesNotThrow { AcademicAuthorization.requireInstitution(Authentication.build("admin", emptyList(), attributes), INSTITUTION, "journey") }
        attributes["realm_access"] = emptyMap<String, Any>()
        assertThrows(AcademicException::class.java) {
            AcademicAuthorization.requireInstitution(Authentication.build("admin", emptyList(), attributes), INSTITUTION, "journey")
        }
    }

    @Test
    fun allowsOnlyTheScopedStudentToRegister() {
        val student = UUID.randomUUID()
        val attributes = hashMapOf<String, Any>(
            "iss" to "issuer",
            "institution_id" to INSTITUTION.toString(),
            "authorization_projection_fresh" to "true",
            "student_id" to student.toString(),
        )
        val actor = Authentication.build("student-subject", listOf("student"), attributes)
        assertDoesNotThrow { AcademicAuthorization.requireRegistration(actor, INSTITUTION, student, null) }
        assertDoesNotThrow { AcademicAuthorization.requireRegistration(valid("operator", "institution-operator"), INSTITUTION, student, "registration") }
        assertEquals(
            "ACADEMIC_SCOPE_DENIED",
            assertThrows(AcademicException::class.java) { AcademicAuthorization.requireRegistration(actor, INSTITUTION, UUID.randomUUID(), null) }.code(),
        )
        assertEquals(
            "ACADEMIC_SCOPE_DENIED",
            assertThrows(AcademicException::class.java) { AcademicAuthorization.requireRegistration(actor, INSTITUTION, null, null) }.code(),
        )
        attributes.remove("student_id")
        assertEquals(
            "ACADEMIC_SCOPE_DENIED",
            assertThrows(AcademicException::class.java) {
                AcademicAuthorization.requireRegistration(Authentication.build("student-subject", listOf("student"), attributes), INSTITUTION, student, null)
            }.code(),
        )
    }

    @Test
    fun rejectsMissingIssuerAndStaleProjection() {
        val missingIssuer = assertThrows(AcademicException::class.java) {
            AcademicAuthorization.requireInstitution(
                Authentication.build("operator", listOf("institution-operator"), mapOf("institution_id" to INSTITUTION.toString(), "authorization_projection_fresh" to "true")),
                INSTITUTION,
                "maintenance",
            )
        }
        assertEquals("ACADEMIC_ACCESS_DENIED", missingIssuer.code())

        val stale = assertThrows(AcademicException::class.java) {
            AcademicAuthorization.requireInstitution(
                Authentication.build("operator", listOf("institution-operator"), mapOf("iss" to "issuer", "institution_id" to INSTITUTION.toString())),
                INSTITUTION,
                "maintenance",
            )
        }
        assertEquals("ACADEMIC_ACCESS_DENIED", stale.code())
    }

    @Test
    fun rejectsCrossInstitutionAndUnauthorizedCorrection() {
        val scope = assertThrows(AcademicException::class.java) {
            AcademicAuthorization.requireInstitution(valid("operator", "institution-operator"), UUID.randomUUID(), "audit")
        }
        assertEquals("ACADEMIC_SCOPE_DENIED", scope.code())
        val correction = assertThrows(AcademicException::class.java) {
            AcademicAuthorization.requireCorrectionAuthority(valid("faculty", "faculty"), INSTITUTION, "correction")
        }
        assertEquals("ACADEMIC_ACCESS_DENIED", correction.code())
    }

    @Test
    fun rejectsEveryMissingIdentityScopeAndReasonBoundary() {
        assertThrows(AcademicException::class.java) { AcademicAuthorization.requireInstitution(null, INSTITUTION, "audit") }
        assertThrows(AcademicException::class.java) { AcademicAuthorization.requireInstitution(valid("operator", "institution-operator"), null, "audit") }
        for (subject in listOf("", " ")) {
            assertThrows(AcademicException::class.java) { AcademicAuthorization.requireInstitution(valid(subject, "faculty"), INSTITUTION, "audit") }
        }
        assertThrows(AcademicException::class.java) { AcademicAuthorization.requireInstitution(valid(null, "faculty"), INSTITUTION, "audit") }
        val attributes = hashMapOf<String, Any>("iss" to "issuer", "institution_id" to INSTITUTION.toString(), "authorization_projection_fresh" to "true")
        attributes["iss"] = " "
        assertThrows(AcademicException::class.java) {
            AcademicAuthorization.requireInstitution(Authentication.build("faculty", listOf("faculty"), attributes), INSTITUTION, "audit")
        }
        attributes["iss"] = "issuer"
        attributes.remove("institution_id")
        assertThrows(AcademicException::class.java) {
            AcademicAuthorization.requireInstitution(Authentication.build("faculty", listOf("faculty"), attributes), INSTITUTION, "audit")
        }
        for (reason in listOf(null, " ")) {
            assertThrows(AcademicException::class.java) {
                AcademicAuthorization.requireInstitution(valid("operator", "institution-operator"), INSTITUTION, reason)
            }
        }
        assertThrows(AcademicException::class.java) { AcademicAuthorization.requireFaculty(valid("faculty", "faculty"), INSTITUTION, null) }
        assertThrows(AcademicException::class.java) { AcademicAuthorization.requireFaculty(valid("faculty", "faculty"), INSTITUTION, "other") }
        assertEquals(
            "ACADEMIC_REASON_REQUIRED",
            assertThrows(AcademicException::class.java) { AcademicAuthorization.requireFaculty(valid("operator", "institution-operator"), INSTITUTION, "operator", null) }.code(),
        )
        assertDoesNotThrow { AcademicAuthorization.requireInstitution(valid("admin", "academic-admin"), INSTITUTION, null) }
        assertDoesNotThrow { AcademicAuthorization.requireCorrectionAuthority(valid("admin", "academic-admin"), INSTITUTION, "audit") }
        assertThrows(AcademicException::class.java) { AcademicAuthorization.requireInstitution(valid("student", "student"), INSTITUTION, "audit") }
    }

    @Test
    fun platformAuthorityRequiresReasonAndRecentMfa() {
        val admin = valid("admin", "platform-super-admin")
        assertThrows(AcademicException::class.java) { AcademicAuthorization.requireInstitution(admin, INSTITUTION, null) }
        assertThrows(AcademicException::class.java) { AcademicAuthorization.requireInstitution(admin, INSTITUTION, " ") }
        assertEquals(
            "ACADEMIC_MFA_REQUIRED",
            assertThrows(AcademicException::class.java) { AcademicAuthorization.requireInstitution(admin, INSTITUTION, "audit") }.code(),
        )
        val attributes = HashMap(admin.attributes)
        attributes["mfa_assurance"] = "MFA_RECENT"
        val assured = Authentication.build("admin", listOf("platform-super-admin"), attributes)
        assertDoesNotThrow { AcademicAuthorization.requireCorrectionAuthority(assured, INSTITUTION, "audit") }
    }

    companion object {
        private val INSTITUTION = UUID.randomUUID()

        private fun valid(subject: String?, role: String): Authentication {
            val attributes = mapOf("iss" to "issuer", "institution_id" to INSTITUTION.toString(), "authorization_projection_fresh" to "true")
            if (subject != null) {
                return Authentication.build(subject, listOf(role), attributes)
            }
            return Proxy.newProxyInstance(
                Authentication::class.java.classLoader,
                arrayOf(Authentication::class.java),
                InvocationHandler { _, method, _ ->
                    when (method.name) {
                        "getName" -> null
                        "getRoles" -> listOf(role)
                        "getAttributes" -> attributes
                        else -> null
                    }
                },
            ) as Authentication
        }
    }
}
