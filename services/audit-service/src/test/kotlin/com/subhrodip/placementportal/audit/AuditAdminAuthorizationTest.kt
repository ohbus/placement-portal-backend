package com.subhrodip.placementportal.audit

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

internal class AuditAdminAuthorizationTest {
    @Test
    fun requiresRecentMfaReasonAndMatchingScope() {
        val institution = UUID.randomUUID()
        val provider = Authentication.build(
            "provider",
            listOf("platform-super-admin"),
            mapOf("mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "keycloak"),
        )
        val operator = Authentication.build(
            "operator",
            listOf("institution-operator"),
            mapOf(
                "institution_id" to institution.toString(),
                "mfa_assurance" to "recent",
                "mfa_assurance_source" to "keycloak",
            ),
        )
        assertTrue(AuditAdminAuthorization.canRead(provider, "GLOBAL_PROVIDER", null, "review", "keycloak"))
        assertTrue(AuditAdminAuthorization.canRead(provider, "INSTITUTION", institution, "review", "keycloak"))
        assertTrue(AuditAdminAuthorization.canRead(operator, "INSTITUTION", institution, "review", "keycloak"))
        for (role in listOf("audit-reader", "ROLE_AUDIT_READER", "ROLE_OPERATOR")) {
            assertTrue(
                AuditAdminAuthorization.canRead(
                    Authentication.build(
                        "operator",
                        listOf(role),
                        mapOf(
                            "institution_id" to institution.toString(),
                            "mfa_assurance" to "MFA_RECENT",
                            "mfa_assurance_source" to "keycloak",
                        ),
                    ),
                    "INSTITUTION",
                    institution,
                    "review",
                    "keycloak",
                ),
            )
        }
        assertFalse(
            AuditAdminAuthorization.canRead(
                Authentication.build(
                    "provider",
                    listOf("platform-super-admin"),
                    mapOf("mfa_assurance_source" to "keycloak"),
                ),
                "GLOBAL_PROVIDER",
                null,
                "review",
                "keycloak",
            ),
        )
        assertFalse(AuditAdminAuthorization.canRead(provider, "GLOBAL_PROVIDER", null, "review", null))
        assertFalse(AuditAdminAuthorization.canRead(provider, "GLOBAL_PROVIDER", null, "review", " "))
        assertFalse(AuditAdminAuthorization.canRead(provider, "GLOBAL_PROVIDER", null, "review", "other-idp"))
        assertFalse(
            AuditAdminAuthorization.canRead(
                Authentication.build(
                    "student",
                    listOf("student"),
                    mapOf(
                        "institution_id" to institution.toString(),
                        "mfa_assurance" to "MFA_RECENT",
                        "mfa_assurance_source" to "keycloak",
                    ),
                ),
                "INSTITUTION",
                institution,
                "review",
                "keycloak",
            ),
        )
        assertFalse(AuditAdminAuthorization.canRead(operator, "GLOBAL_PROVIDER", null, "review", "keycloak"))
        assertFalse(AuditAdminAuthorization.canRead(operator, "INSTITUTION", UUID.randomUUID(), "review", "keycloak"))
        assertFalse(AuditAdminAuthorization.canRead(provider, "INSTITUTION", null, "review", "keycloak"))
        assertFalse(AuditAdminAuthorization.canRead(provider, "INVALID", institution, "review", "keycloak"))
        assertFalse(AuditAdminAuthorization.canRead(provider, "GLOBAL_PROVIDER", null, " ", "keycloak"))
        assertFalse(AuditAdminAuthorization.canRead(provider, "GLOBAL_PROVIDER", null, null, "keycloak"))
        assertFalse(
            AuditAdminAuthorization.canRead(
                Authentication.build(
                    "provider",
                    listOf("platform-super-admin"),
                    mapOf("mfa_assurance" to "MFA_STALE", "mfa_assurance_source" to "keycloak"),
                ),
                "GLOBAL_PROVIDER",
                null,
                "review",
                "keycloak",
            ),
        )
        assertFalse(AuditAdminAuthorization.canRead(null, "GLOBAL_PROVIDER", null, "review", "keycloak"))
        assertFalse(
            AuditAdminAuthorization.canRead(
                Authentication.build(
                    "provider",
                    listOf("student"),
                    mapOf("mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "keycloak"),
                ),
                "GLOBAL_PROVIDER",
                null,
                "review",
                "keycloak",
            ),
        )
        assertFalse(
            AuditAdminAuthorization.canRead(
                Authentication.build("provider", listOf("platform-super-admin"), emptyMap()),
                "GLOBAL_PROVIDER",
                null,
                "review",
                "keycloak",
            ),
        )
        assertTrue(
            AuditAdminAuthorization.canRead(
                Authentication.build(
                    "provider",
                    listOf("ROLE_PLATFORM_SUPER_ADMIN"),
                    mapOf("mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "keycloak"),
                ),
                "GLOBAL_PROVIDER",
                null,
                "review",
                "keycloak",
            ),
        )
        assertTrue(
            AuditAdminAuthorization.canRead(
                Authentication.build(
                    "provider",
                    listOf("student", "platform-super-admin"),
                    mapOf("mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "keycloak"),
                ),
                "GLOBAL_PROVIDER",
                null,
                "review",
                "keycloak",
            ),
        )
        assertNull(AuditAdminAuthorization.institution(null))
        assertNull(AuditAdminAuthorization.institution(Authentication.build("operator", emptyList(), emptyMap())))
        assertNull(
            AuditAdminAuthorization.institution(
                Authentication.build("operator", emptyList(), mapOf("institution_id" to "invalid")),
            ),
        )
    }
}
