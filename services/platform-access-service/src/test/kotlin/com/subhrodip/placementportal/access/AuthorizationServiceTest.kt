package com.subhrodip.placementportal.access

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.util.UUID
import javax.sql.DataSource

internal class AuthorizationServiceTest {
    @Test
    fun mapsIssuerAndSubjectAndDoesNotUseEmailAsIdentity() {
        val service = service()
        val authentication = Authentication.build(
            "subject-123",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://issuer.example/realms/hei",
                "email" to "mutable@example.test",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to SYNTHETIC_MFA_SOURCE
            )
        )

        val principal = service.principal(authentication)

        assertEquals("https://issuer.example/realms/hei", principal.issuer())
        assertEquals("subject-123", principal.subject())
        assertTrue(principal.superAdmin())
        assertTrue(principal.mfaRecent())
    }

    @Test
    fun requiresMfaForProviderAdministration() {
        val service = service()
        val authentication = Authentication.build(
            "subject-123",
            listOf("platform-super-admin"),
            mapOf("iss" to "https://issuer.example", "acr" to "1")
        )

        var denied = false
        try {
            service.requireGlobalMutation(authentication, "support investigation")
        } catch (_: AuthorizationService.AccessDeniedException) {
            denied = true
        }
        assertTrue(denied)
        assertFalse(service.principal(authentication).mfaRecent())
    }

    @Test
    fun mapsKeycloakRealmAccessSuperAdminRoleWithoutUsingOtherClaims() {
        val service = service()
        val authentication = Authentication.build(
            "subject-123",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example/realms/hei",
                "email" to "ordinary-user@example.test",
                "realm_access" to mapOf("roles" to listOf("platform-super-admin")),
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to SYNTHETIC_MFA_SOURCE
            )
        )

        val principal = service.principal(authentication)

        assertTrue(principal.superAdmin())
        assertTrue(principal.mfaRecent())

        val unrelatedRole = Authentication.build(
            "subject-456",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example/realms/hei",
                "realm_access" to mapOf("roles" to listOf("platform-admin")),
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to SYNTHETIC_MFA_SOURCE
            )
        )
        assertFalse(service.principal(unrelatedRole).superAdmin())
    }

    @Test
    fun requiresExplicitRecentMfaAssuranceForProviderAdministration() {
        val service = service()
        val authentication = Authentication.build(
            "subject-123",
            listOf("platform-super-admin"),
            mapOf("iss" to "https://issuer.example", "acr" to "2")
        )

        assertThrows(AuthorizationService.AccessDeniedException::class.java) {
            service.requireGlobalMutation(authentication, "support investigation")
        }
        assertFalse(service.principal(authentication).mfaRecent())
    }

    @Test
    fun doesNotUseInstitutionMembershipWhenSuperAdminMfaIsStale() {
        val service = service()
        val authentication = Authentication.build(
            "subject-123",
            listOf("platform-super-admin"),
            mapOf("iss" to "https://issuer.example")
        )

        assertFalse(service.hasInstitutionMembership(authentication, UUID.randomUUID()))
    }

    @Test
    fun superAdminWithoutRecentMfaCannotFallBackToInstitutionMembership() {
        val service = service()
        val authentication = Authentication.build(
            "subject-123",
            listOf("platform-super-admin"),
            mapOf("iss" to "https://issuer.example", "mfa_assurance" to "MFA_REQUIRED")
        )

        assertFalse(service.hasInstitutionMembership(authentication, UUID.randomUUID()))
    }

    @Test
    fun rejectsMissingIssuerInsteadOfCreatingAnUnscopedPrincipal() {
        val service = service()
        val authentication = Authentication.build("subject-123", emptyList(), emptyMap())

        assertThrows(AuthorizationService.AccessDeniedException::class.java) { service.principal(authentication) }
    }

    @Test
    fun rejectsOverlongReasonBeforeAuthenticationLookup() {
        val service = service()
        val authentication = Authentication.build("subject-123", emptyList(), emptyMap())

        val exception = assertThrows(AuthorizationService.AccessDeniedException::class.java) {
            service.requireGlobalMutation(authentication, "x".repeat(501))
        }

        assertEquals(PlatformError.INVALID_REQUEST, exception.error())
    }

    @Test
    fun rejectsRecentMfaWithUnexpectedProvenance() {
        val service = service()
        val authentication = Authentication.build(
            "subject-123",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://issuer.example",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "synthetic-test-only-other"
            )
        )

        assertFalse(service.principal(authentication).mfaRecent())
    }

    companion object {
        private const val SYNTHETIC_MFA_SOURCE = "synthetic-test-only"

        private fun service(): AuthorizationService = AuthorizationService(noopDataSource(), SYNTHETIC_MFA_SOURCE)

        private fun noopDataSource(): DataSource {
            val statement = Proxy.newProxyInstance(
                AuthorizationServiceTest::class.java.classLoader,
                arrayOf(PreparedStatement::class.java)
            ) { _, method, _ ->
                if (method.name == "executeUpdate") 1 else defaultValue(method.returnType)
            }
            val connection = Proxy.newProxyInstance(
                AuthorizationServiceTest::class.java.classLoader,
                arrayOf(Connection::class.java)
            ) { _, method, _ ->
                if (method.name == "prepareStatement") statement else defaultValue(method.returnType)
            }
            return Proxy.newProxyInstance(
                AuthorizationServiceTest::class.java.classLoader,
                arrayOf(DataSource::class.java)
            ) { _, method, _ ->
                if (method.name == "getConnection") connection else defaultValue(method.returnType)
            } as DataSource
        }

        private fun defaultValue(type: Class<*>): Any? {
            if (!type.isPrimitive) return null
            return when (type) {
                Boolean::class.javaPrimitiveType -> false
                Char::class.javaPrimitiveType -> '\u0000'
                Byte::class.javaPrimitiveType -> 0.toByte()
                Short::class.javaPrimitiveType -> 0.toShort()
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0F
                Double::class.javaPrimitiveType -> 0.0
                else -> null
            }
        }
    }
}
