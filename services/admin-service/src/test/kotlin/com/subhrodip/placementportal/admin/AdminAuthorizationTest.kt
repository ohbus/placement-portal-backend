package com.subhrodip.placementportal.admin

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

internal class AdminAuthorizationTest {
    private val authorization = AdminAuthorization(MFA_SOURCE)
    private val institutionId = UUID.randomUUID()

    @Test
    fun institutionOperatorCanReadOwnInstitution() {
        val authentication = Authentication.build(
            "operator",
            listOf("institution-operator"),
            mapOf("institution_id" to institutionId.toString(), "mfa_assurance" to "configured"),
        )
        assertTrue(authorization.canRead(authentication, institutionId, null))
        assertFalse(authorization.canRead(authentication, UUID.randomUUID(), null))
    }

    @Test
    fun providerGlobalReadRequiresRecentMfaAndReason() {
        val authentication = Authentication.build(
            "provider",
            listOf("platform-super-admin"),
            mapOf("mfa_assurance" to "recent", "mfa_assurance_source" to MFA_SOURCE),
        )
        assertTrue(authorization.canRead(authentication, null, "support"))
        assertFalse(authorization.canRead(authentication, null, null))
    }

    @Test
    fun institutionOperatorCannotReadGlobalProviderScope() {
        val operator = Authentication.build(
            "operator",
            listOf("institution-operator"),
            mapOf("institution_id" to institutionId.toString(), "mfa_assurance" to "recent"),
        )
        assertFalse(authorization.canRead(operator, null, "support"))
    }

    @Test
    fun unknownOrMissingAuthenticationFailsClosed() {
        assertFalse(authorization.canRead(null, institutionId, "support"))
        val authentication = Authentication.build("user", listOf("student"), emptyMap())
        assertFalse(authorization.canRead(authentication, institutionId, "support"))
        assertFalse(authorization.visibleScope(authentication, institutionId) == institutionId.toString())
    }

    @Test
    fun providerReasonAndMfaAreRequiredForGlobalAndInstitutionReads() {
        for (role in listOf("platform-super-admin", "ROLE_PLATFORM_SUPER_ADMIN")) {
            for (assurance in listOf("recent", "MFA_RECENT")) {
                val provider = Authentication.build(
                    "provider",
                    listOf(role),
                    mapOf("mfa_assurance" to assurance, "mfa_assurance_source" to MFA_SOURCE),
                )
                for (scope in arrayOf<UUID?>(null, institutionId)) {
                    assertTrue(authorization.canRead(provider, scope, "synthetic support"))
                    assertFalse(authorization.canRead(provider, scope, null))
                    assertFalse(authorization.canRead(provider, scope, " "))
                    assertFalse(AdminAuthorization().canRead(provider, scope, "synthetic support"))
                }
            }
            for (attributes in listOf(
                emptyMap<String, Any>(),
                mapOf<String, Any>("mfa_assurance" to "configured", "mfa_assurance_source" to MFA_SOURCE),
                mapOf<String, Any>("mfa_assurance" to "recent"),
                mapOf<String, Any>("mfa_assurance" to "recent", "mfa_assurance_source" to "wrong-source"),
            )) {
                val provider = Authentication.build("provider", listOf(role), attributes)
                assertFalse(authorization.canRead(provider, null, "support"))
                assertFalse(authorization.canRead(provider, institutionId, "support"))
            }
        }
    }

    @Test
    fun visibleScopeRequiresProviderRoleAndMatchingInstitution() {
        assertEquals("DENIED", authorization.visibleScope(null, institutionId))
        for (role in listOf("institution-operator", "ROLE_INSTITUTION_OPERATOR")) {
            val operator = Authentication.build(
                "operator",
                listOf(role),
                mapOf("institution_id" to institutionId.toString()),
            )
            assertEquals(institutionId.toString(), authorization.visibleScope(operator, institutionId))
            assertEquals("DENIED", authorization.visibleScope(operator, UUID.randomUUID()))
            assertEquals("DENIED", authorization.visibleScope(operator, null))
            assertFalse(
                authorization.canRead(
                    Authentication.build("operator", listOf(role), emptyMap()),
                    institutionId,
                    "support",
                ),
            )
        }
        val provider = Authentication.build("provider", listOf("platform-super-admin"))
        assertEquals("GLOBAL_PROVIDER", authorization.visibleScope(provider, null))
        assertEquals(institutionId.toString(), authorization.visibleScope(provider, institutionId))
    }

    @Test
    fun replayRequiresProviderMfaReasonAndBoundedIdempotency() {
        val provider = Authentication.build("provider", listOf("platform-super-admin"), REPLAY_CLAIMS)
        assertTrue(authorization.canReplay(provider, "support", "replay-0001"))
        assertFalse(authorization.canReplay(provider, null, "replay-0001"))
        assertFalse(authorization.canReplay(provider, " ", "replay-0001"))
        assertFalse(authorization.canReplay(provider, "support", null))
        assertFalse(authorization.canReplay(provider, "support", "short"))
        assertFalse(authorization.canReplay(provider, "support", " ".repeat(8)))
        assertFalse(authorization.canReplay(provider, "support", "x".repeat(129)))
        assertFalse(authorization.canReplay(provider, "x".repeat(501), "replay-0001"))
        assertFalse(authorization.canReplay(null, "support", "replay-0001"))
        assertFalse(AdminAuthorization().canReplay(provider, "support", "replay-0001"))
        assertFalse(
            authorization.canReplay(
                Authentication.build(
                    "provider",
                    listOf("platform-super-admin"),
                    mapOf("iss" to "https://synthetic.example.test", "mfa_assurance" to "MFA_RECENT"),
                ),
                "support",
                "replay-0001",
            ),
        )
        assertFalse(
            authorization.canReplay(
                Authentication.build("operator", listOf("institution-operator"), REPLAY_CLAIMS),
                "support",
                "replay-0001",
            ),
        )
        assertFalse(
            authorization.canReplay(
                Authentication.build(
                    "provider",
                    listOf("platform-super-admin"),
                    mapOf("iss" to "https://synthetic.example.test"),
                ),
                "support",
                "replay-0001",
            ),
        )
        assertFalse(authorization.canReplay(provider, "support", "replay-0001", "GLOBAL_PROVIDER", institutionId))

        val institution = UUID.randomUUID()
        val operator = Authentication.build(
            "operator",
            listOf("institution-operator"),
            mapOf(
                "institution_id" to institution.toString(),
                "iss" to "https://synthetic.example.test",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to MFA_SOURCE,
            ),
        )
        assertTrue(authorization.canReplay(operator, "support", "replay-0001", "INSTITUTION", institution))
        assertFalse(authorization.canReplay(operator, "support", "replay-0001", "INSTITUTION", null))
        assertFalse(authorization.canReplay(operator, "support", "replay-0001", "INSTITUTION", UUID.randomUUID()))
        assertFalse(authorization.canReplay(operator, "support", "replay-0001", "GLOBAL_PROVIDER", null))
        assertFalse(authorization.canReplay(operator, "support", "replay-0001", "UNKNOWN", institution))
        assertFalse(
            authorization.canReplay(
                Authentication.build("student", listOf("student"), REPLAY_CLAIMS),
                "support",
                "replay-0001",
                "INSTITUTION",
                institution,
            ),
        )
    }

    @Test
    fun replayAcceptsSyntheticMfaOnlyInLocalProfile() {
        val provider = Authentication.build(
            "provider",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://synthetic.example.test",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "synthetic-test-only",
            ),
        )
        assertFalse(AdminAuthorization("synthetic-test-only").canReplay(provider, "support", "replay-0001"))
        assertFalse(AdminAuthorization("synthetic-test-only", false).canReplay(provider, "support", "replay-0001"))
        assertFalse(AdminAuthorization("wrong-source", true).canReplay(provider, "support", "replay-0001"))
        assertTrue(AdminAuthorization("synthetic-test-only", true).canReplay(provider, "support", "replay-0001"))
        assertTrue(
            AdminAuthorization("authenticator-backed", false).canReplay(
                Authentication.build("provider", listOf("platform-super-admin"), REPLAY_CLAIMS),
                "support",
                "replay-0001",
            ),
        )
        assertEquals("MFA_REQUIRED", authorization.mfaAssurance(null))
        assertEquals(
            "MFA_REQUIRED",
            authorization.mfaAssurance(Authentication.build("provider", listOf("platform-super-admin"), emptyMap())),
        )
        assertEquals("MFA_RECENT", AdminAuthorization("synthetic-test-only", true).mfaAssurance(provider))
    }

    @Test
    fun replayRejectsMissingOrInvalidIdentityClaims() {
        for (attributes in listOf(
            emptyMap<String, Any>(),
            mapOf<String, Any>("iss" to 1),
            mapOf<String, Any>("iss" to " "),
            mapOf<String, Any>("iss" to "x".repeat(501)),
        )) {
            assertFalse(
                authorization.canReplay(
                    Authentication.build("provider", listOf("platform-super-admin"), attributes),
                    "support",
                    "replay-0001",
                ),
            )
        }
        for (subject in listOf(" ", "x".repeat(501))) {
            assertFalse(
                authorization.canReplay(
                    Authentication.build(subject, listOf("platform-super-admin"), REPLAY_CLAIMS),
                    "support",
                    "replay-0001",
                ),
            )
        }
    }

    private companion object {
        private const val MFA_SOURCE = "authenticator-backed"
        private val REPLAY_CLAIMS: Map<String, Any> = mapOf(
            "iss" to "https://synthetic.example.test",
            "mfa_assurance" to "MFA_RECENT",
            "mfa_assurance_source" to MFA_SOURCE,
        )
    }
}
