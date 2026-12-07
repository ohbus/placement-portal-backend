package com.subhrodip.placementportal.access

import com.subhrodip.placementportal.errors.ErrorCatalog
import com.subhrodip.placementportal.errors.ErrorDefinition
import com.subhrodip.placementportal.errors.GovernedException
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.util.UUID
import javax.sql.DataSource

internal class ReplayAuthorizationTest {
    @Test
    fun requiresAuthorizedOperatorMfaAndReason() {
        authorized("synthetic replay").requireAuthorized()

        assertDenied(authentication("synthetic-actor", superAdmin = false, mfaRecent = true), "synthetic replay", ErrorCatalog.ACCESS_DENIED)
        assertDenied(authentication("synthetic-actor", superAdmin = true, mfaRecent = false), "synthetic replay", ErrorCatalog.MFA_REQUIRED)
        assertDenied(authentication("synthetic-actor", superAdmin = true, mfaRecent = true), " ", ErrorCatalog.REASON_REQUIRED)
        assertDenied(authentication("synthetic-actor", superAdmin = true, mfaRecent = true), null, ErrorCatalog.REASON_REQUIRED)
        assertTrue(
            ReplayAuthorization(
                authentication("synthetic-actor", superAdmin = false, mfaRecent = true),
                authorizationService(),
                null,
                UUID.randomUUID(),
                null
            ).hasAuditableContext()
        )
    }

    @Test
    fun requiresIssuerSubjectAndCorrelationForAudit() {
        authorized("synthetic replay").requireAuditable()

        val exception = assertThrows(GovernedException::class.java) {
            ReplayAuthorization(
                authentication("synthetic-actor", superAdmin = true, mfaRecent = true),
                authorizationService(),
                "synthetic replay",
                null,
                null
            ).requireAuditable()
        }
        assertEquals(ErrorCatalog.ACCESS_DENIED, exception.definition())
    }

    @Test
    fun rejectsMalformedTraceparentAndOversizedAuditFields() {
        assertAuditDenied(
            ReplayAuthorization(
                authentication("synthetic-actor", superAdmin = true, mfaRecent = true),
                authorizationService(),
                "synthetic replay",
                UUID.randomUUID(),
                "not-a-traceparent"
            )
        )

        assertAuditDenied(
            ReplayAuthorization(
                authentication("synthetic-actor", superAdmin = true, mfaRecent = true),
                authorizationService(),
                "x".repeat(501),
                UUID.randomUUID(),
                null
            )
        )
    }

    @Test
    fun rejectsOversizedIssuerAndSubjectAtAuditBoundary() {
        val oversizedIssuer = Authentication.build(
            "synthetic-actor",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://" + "i".repeat(495),
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "synthetic-test-only"
            )
        )
        assertAuditDenied(
            ReplayAuthorization(
                oversizedIssuer,
                authorizationService(),
                "synthetic replay",
                UUID.randomUUID(),
                null
            )
        )

        val oversizedSubject = Authentication.build(
            "s".repeat(501),
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://synthetic-issuer",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "synthetic-test-only"
            )
        )
        assertAuditDenied(
            ReplayAuthorization(
                oversizedSubject,
                authorizationService(),
                "synthetic replay",
                UUID.randomUUID(),
                null
            )
        )
    }

    @Test
    fun defensivePrincipalChecksRemainFailClosed() {
        val nullSubject = overriddenPrincipal(
            AuthorizationService.Principal("https://synthetic-issuer", null, true, true)
        )
        assertDeniedForAudit(nullSubject, ErrorCatalog.ACCESS_DENIED)

        val blankSubject = overriddenPrincipal(
            AuthorizationService.Principal("https://synthetic-issuer", " ", true, true)
        )
        assertDeniedForAudit(blankSubject, ErrorCatalog.ACCESS_DENIED)

        val blankIssuer = overriddenPrincipal(
            AuthorizationService.Principal(" ", "synthetic-actor", true, true)
        )
        assertDeniedForAudit(blankIssuer, ErrorCatalog.ACCESS_DENIED)

        val nullIssuer = overriddenPrincipal(
            AuthorizationService.Principal(null, "synthetic-actor", true, true)
        )
        assertDeniedForAudit(nullIssuer, ErrorCatalog.ACCESS_DENIED)
    }

    @Test
    fun derivesIdentityAndAuthorizationFromValidatedContext() {
        val authorization = authorized("synthetic replay")

        assertEquals("synthetic-actor", authorization.actorId())
        assertEquals("synthetic-actor", authorization.subject())
        assertEquals("https://synthetic-issuer", authorization.issuer())
    }

    @Test
    fun rejectsMissingIssuerBeforeReplayAuthorization() {
        val authentication = Authentication.build(
            "synthetic-actor",
            listOf("platform-super-admin"),
            mapOf("mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "synthetic-test-only")
        )

        assertThrows(AuthorizationService.AccessDeniedException::class.java) {
            ReplayAuthorization(
                authentication,
                authorizationService(),
                "synthetic replay",
                UUID.randomUUID(),
                null
            )
        }
    }

    companion object {
        private fun authorized(reason: String): ReplayAuthorization =
            ReplayAuthorization(
                authentication("synthetic-actor", superAdmin = true, mfaRecent = true),
                authorizationService(),
                reason,
                UUID.randomUUID(),
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
            )

        private fun authentication(subject: String, superAdmin: Boolean, mfaRecent: Boolean): Authentication =
            Authentication.build(
                subject,
                if (superAdmin) listOf("platform-super-admin") else emptyList(),
                mapOf(
                    "iss" to "https://synthetic-issuer",
                    "mfa_assurance" to if (mfaRecent) "MFA_RECENT" else "MFA_REQUIRED",
                    "mfa_assurance_source" to "synthetic-test-only"
                )
            )

        private fun authorizationService(): AuthorizationService =
            AuthorizationService(authorizationDataSource(), "synthetic-test-only")

        private fun connection(): Connection {
            val statement = Proxy.newProxyInstance(
                ReplayAuthorizationTest::class.java.classLoader,
                arrayOf(PreparedStatement::class.java)
            ) { _, method, _ ->
                if (method.name == "executeUpdate") 1 else defaultValue(method.returnType)
            } as PreparedStatement
            return Proxy.newProxyInstance(
                ReplayAuthorizationTest::class.java.classLoader,
                arrayOf(Connection::class.java)
            ) { _, method, _ ->
                if (method.name == "prepareStatement") statement else defaultValue(method.returnType)
            } as Connection
        }

        private fun defaultValue(type: Class<*>): Any? {
            if (!type.isPrimitive) return null
            if (type == Boolean::class.javaPrimitiveType) return false
            if (type == Int::class.javaPrimitiveType) return 0
            return null
        }

        private fun assertDenied(authentication: Authentication, reason: String?, expected: ErrorDefinition) {
            val authorization = ReplayAuthorization(
                authentication,
                authorizationService(),
                reason,
                UUID.randomUUID(),
                null
            )
            val exception = assertThrows(GovernedException::class.java) { authorization.requireAuthorized() }
            assertEquals(expected, exception.definition())
        }

        private fun assertAuditDenied(authorization: ReplayAuthorization) {
            val exception = assertThrows(GovernedException::class.java) { authorization.requireAuditable() }
            assertEquals(ErrorCatalog.ACCESS_DENIED, exception.definition())
        }

        private fun assertDeniedForAudit(service: AuthorizationService, definition: ErrorDefinition) {
            val authorization = ReplayAuthorization(
                authentication("synthetic-actor", superAdmin = true, mfaRecent = true),
                service,
                "synthetic replay",
                UUID.randomUUID(),
                null
            )
            val exception = assertThrows(GovernedException::class.java) { authorization.requireAuditable() }
            assertEquals(definition, exception.definition())
        }

        private fun overriddenPrincipal(principal: AuthorizationService.Principal): AuthorizationService {
            return object : AuthorizationService(authorizationDataSource(), "synthetic-test-only") {
                override fun principal(authentication: Authentication): Principal = principal
            }
        }

        private fun authorizationDataSource(): DataSource {
            return Proxy.newProxyInstance(
                ReplayAuthorizationTest::class.java.classLoader,
                arrayOf(DataSource::class.java)
            ) { _, method, _ ->
                if (method.name == "getConnection") connection() else defaultValue(method.returnType)
            } as DataSource
        }
    }
}
