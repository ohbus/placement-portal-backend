package com.subhrodip.placementportal.communication

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.UUID

internal class NoticeAuthorizationTest {
    @Test
    fun deniesEveryMissingOrAmbiguousTrustBoundary() {
        assertDenied(null, INSTITUTION, "reason", "MFA_RECENT")
        val nullName = Proxy.newProxyInstance(
            Authentication::class.java.classLoader,
            arrayOf(Authentication::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "getName" -> null
                "getAttributes" -> mapOf("institution_id" to INSTITUTION.toString())
                "getRoles" -> listOf("ROLE_OPERATOR")
                else -> null
            }
        } as Authentication
        assertDenied(nullName, INSTITUTION, "reason", "MFA_RECENT")
        assertDenied(
            Authentication.build("", listOf("ROLE_OPERATOR"), mapOf("institution_id" to INSTITUTION.toString())),
            INSTITUTION, "reason", "MFA_RECENT"
        )
        assertDenied(
            Authentication.build("operator", listOf("ROLE_OPERATOR"), mapOf("institution_id" to INSTITUTION.toString())),
            null, "reason", "MFA_RECENT"
        )
        assertDenied(
            Authentication.build("operator", listOf("ROLE_OPERATOR"), mapOf("institution_id" to INSTITUTION.toString())),
            INSTITUTION, "", "MFA_RECENT"
        )
        assertDenied(
            Authentication.build("operator", listOf("ROLE_OPERATOR"), mapOf("institution_id" to INSTITUTION.toString())),
            INSTITUTION, null, "MFA_RECENT"
        )
        assertDenied(
            Authentication.build("operator", listOf("ROLE_OPERATOR"), mapOf("institution_id" to INSTITUTION.toString())),
            INSTITUTION, "reason", null
        )
        assertDenied(
            Authentication.build("operator", listOf("ROLE_OPERATOR"), mapOf("institution_id" to INSTITUTION.toString())),
            INSTITUTION, "reason", "MFA_STALE"
        )
        assertDenied(
            Authentication.build("operator", listOf("ROLE_OPERATOR"), emptyMap()),
            INSTITUTION, "reason", "MFA_RECENT"
        )
        assertDenied(
            Authentication.build("operator", listOf("ROLE_OPERATOR"), mapOf("institution_id" to UUID.randomUUID().toString())),
            INSTITUTION, "reason", "MFA_RECENT"
        )
        assertDenied(
            Authentication.build("operator", emptyList(), mapOf("institution_id" to INSTITUTION.toString())),
            INSTITUTION, "reason", "MFA_RECENT"
        )
        assertDenied(
            Authentication.build("operator", listOf("ROLE_STUDENT"), mapOf("institution_id" to INSTITUTION.toString())),
            INSTITUTION, "reason", "MFA_RECENT"
        )
    }

    @Test
    fun acceptsOperatorAndProviderSuperAdminRoles() {
        assertDoesNotThrow {
            NoticeAuthorization.requireOperator(
                Authentication.build("operator", listOf("ROLE_OPERATOR"), mapOf("institution_id" to INSTITUTION.toString())),
                INSTITUTION, "reason", "MFA_RECENT"
            )
        }
        assertDoesNotThrow {
            NoticeAuthorization.requireOperator(
                Authentication.build("admin", listOf("ROLE_PROVIDER_SUPER_ADMIN"), mapOf("institution_id" to INSTITUTION.toString())),
                INSTITUTION, "reason", "MFA_RECENT"
            )
        }
        assertDoesNotThrow {
            NoticeAuthorization.requireOperator(
                Authentication.build("provider", listOf("platform-super-admin"), mapOf("institution_id" to INSTITUTION.toString())),
                INSTITUTION, "reason", "MFA_RECENT"
            )
        }
        assertDoesNotThrow {
            NoticeAuthorization.requireOperator(
                Authentication.build("provider", listOf("ROLE_PLATFORM_SUPER_ADMIN"), mapOf("institution_id" to INSTITUTION.toString())),
                INSTITUTION, "reason", "MFA_RECENT"
            )
        }
    }

    private companion object {
        val INSTITUTION: UUID = UUID.randomUUID()

        fun assertDenied(authentication: Authentication?, institution: UUID?, reason: String?, mfa: String?) {
            assertEquals(
                NoticeException.Code.FORBIDDEN,
                assertThrows(NoticeException::class.java) {
                    NoticeAuthorization.requireOperator(authentication, institution, reason, mfa)
                }.code()
            )
        }
    }
}
