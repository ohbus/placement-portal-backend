package com.subhrodip.placementportal.finance

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Test

import java.lang.reflect.Proxy
import java.util.HashMap
import java.util.UUID

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows

class FinanceAuthorizationTest {
    private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101")
    private val STUDENT = UUID.fromString("00000000-0000-0000-0000-000000000102")
    private val authorization = FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed")

    @Test
    fun institutionScopeAndTrustedPrincipalAreRequired() {
        assertThrows(FinanceException::class.java, { authorization.requireInstitution(null, INSTITUTION) })
        assertThrows(FinanceException::class.java, { authorization.requireInstitution(actor(listOf()), null) })
        for (claim in listOf("iss", "sub", "aud", "institution_id")) {
            val claims = claims()
            claims.remove(claim)
            assertThrows(FinanceException::class.java, { authorization.requireInstitution(
                    Authentication.build("subject", claims), INSTITUTION) }, claim)
            claims.put(claim, "untrusted")
            assertThrows(FinanceException::class.java, { authorization.requireInstitution(
                    Authentication.build("subject", claims), INSTITUTION) }, claim)
        }
        assertDoesNotThrow({ authorization.requireInstitution(actor(listOf()), INSTITUTION) })
        val claims = claims()
        claims.put("aud", listOf("another", "finance"))
        assertDoesNotThrow({ authorization.requireInstitution(Authentication.build("subject", claims), INSTITUTION) })
    }

    @Test
    fun operatorRequiresRoleExactMfaSourceAndReason() {
        assertDoesNotThrow({ authorization.requireOperator(actor(listOf("finance.operator")), INSTITUTION, "approval") })
        assertThrows(FinanceException::class.java, { authorization.requireOperator(actor(listOf()), INSTITUTION, "approval") })
        assertThrows(FinanceException::class.java, { authorization.requireOperator(actor(listOf("finance.operator")), INSTITUTION, " ") })
        for (claim in listOf("mfa_assurance", "mfa_assurance_source")) {
            val claims = claims()
            claims.remove(claim)
            assertThrows(FinanceException::class.java, { authorization.requireOperator(
                    Authentication.build("subject", listOf("finance.operator"), claims), INSTITUTION, "approval") })
            claims.put(claim, "RECENT")
            assertThrows(FinanceException::class.java, { authorization.requireOperator(
                    Authentication.build("subject", listOf("finance.operator"), claims), INSTITUTION, "approval") })
        }
        val directRoles = claims()
        directRoles.put("roles", listOf("finance.operator"))
        assertDoesNotThrow({ authorization.requireOperator(
                Authentication.build("subject", listOf(), directRoles), INSTITUTION, "approval") })
        val realmRoles = claims()
        realmRoles.put("realm_access", mapOf("roles" to listOf("finance.operator")))
        assertDoesNotThrow({ authorization.requireOperator(
                Authentication.build("subject", listOf(), realmRoles), INSTITUTION, "approval") })
    }

    @Test
    fun callbacksRequireDedicatedAdapterAuthority() {
        assertDoesNotThrow({ authorization.requireCallback(actor(listOf("finance.callback")), INSTITUTION) })
        assertThrows(FinanceException::class.java, { authorization.requireCallback(actor(listOf("student")), INSTITUTION) })
        val claims = claims()
        claims.remove("payment_adapter")
        assertThrows(FinanceException::class.java, { authorization.requireCallback(
                Authentication.build("subject", listOf("finance.callback"), claims), INSTITUTION) })
        claims.put("payment_adapter", "external")
        assertThrows(FinanceException::class.java, { authorization.requireCallback(
                Authentication.build("subject", listOf("finance.callback"), claims), INSTITUTION) })
    }

    @Test
    fun studentsCannotPayAnotherStudentsDemand() {
        assertDoesNotThrow({ authorization.requireStudentOwner(actor(listOf("student")), INSTITUTION, STUDENT) })
        assertThrows(FinanceException::class.java, { authorization.requireStudentOwner(actor(listOf("student")), INSTITUTION, UUID.randomUUID()) })
        assertThrows(FinanceException::class.java, { authorization.requireStudentOwner(actor(listOf("finance.operator")), INSTITUTION, STUDENT) })
    }

    @Test
    fun paymentRolesAreReadFromKeycloakClaims() {
        val claims = claims()
        claims.put("roles", listOf("student"))
        assertDoesNotThrow({ authorization.requirePaymentActor(
                Authentication.build("subject", listOf(), claims), INSTITUTION, STUDENT, "payment") })
        val realmRoles = claims()
        realmRoles.put("realm_access", mapOf("roles" to listOf("student")))
        assertDoesNotThrow({ authorization.requirePaymentActor(
                Authentication.build("subject", listOf(), realmRoles), INSTITUTION, STUDENT, "payment") })
        assertDoesNotThrow({ authorization.requirePaymentActor(
                actor(listOf("finance.operator")), INSTITUTION, STUDENT, "operator payment") })
        assertThrows(FinanceException::class.java, { authorization.requirePaymentActor(
                actor(listOf()), INSTITUTION, STUDENT, "operator payment") })
        assertThrows(FinanceException::class.java, { authorization.requirePaymentActor(
                actor(listOf("finance.operator")), INSTITUTION, STUDENT, null) })
        assertThrows(FinanceException::class.java, { authorization.requirePaymentActor(
                actor(listOf("finance.operator")), INSTITUTION, STUDENT, " ") })
        val staleMfa = claims()
        staleMfa.put("mfa_assurance", "MFA_STALE")
        assertThrows(FinanceException::class.java, { authorization.requirePaymentActor(
                Authentication.build("subject", listOf("finance.operator"), staleMfa), INSTITUTION, STUDENT,
                "operator payment") })
        val wrongSource = claims()
        wrongSource.put("mfa_assurance_source", "untrusted")
        assertThrows(FinanceException::class.java, { authorization.requirePaymentActor(
                Authentication.build("subject", listOf("finance.operator"), wrongSource), INSTITUTION, STUDENT,
                "operator payment") })
        val prefixed = claims()
        prefixed.put("roles", listOf("ROLE_FINANCE_OPERATOR"))
        assertDoesNotThrow({ authorization.requirePaymentActor(
                Authentication.build("subject", listOf(), prefixed), INSTITUTION, STUDENT, "operator payment") })
        assertDoesNotThrow({ authorization.requireOperator(
                actor(listOf("ROLE_FINANCE_OPERATOR")), INSTITUTION, "approval") })
        val noRoles = claims()
        noRoles.put("roles", listOf("other"))
        assertThrows(FinanceException::class.java, { authorization.requirePaymentActor(
                Authentication.build("subject", listOf(), noRoles), INSTITUTION, STUDENT, "operator payment") })
        val scalarOther = claims()
        scalarOther.put("roles", "other")
        assertThrows(FinanceException::class.java, { authorization.requirePaymentActor(
                Authentication.build("subject", listOf(), scalarOther), INSTITUTION, STUDENT, "operator payment") })
        val scalarMatch = claims()
        scalarMatch.put("roles", "finance.operator")
        assertDoesNotThrow({ authorization.requirePaymentActor(
                Authentication.build("subject", listOf(), scalarMatch), INSTITUTION, STUDENT, "operator payment") })
        val scalarPrefixed = claims()
        scalarPrefixed.put("roles", "ROLE_FINANCE_OPERATOR")
        assertDoesNotThrow({ authorization.requirePaymentActor(
                Authentication.build("subject", listOf(), scalarPrefixed), INSTITUTION, STUDENT,
                "operator payment") })
        val realmOther = claims()
        realmOther.put("realm_access", mapOf("roles" to listOf("other")))
        assertThrows(FinanceException::class.java, { authorization.requirePaymentActor(
                Authentication.build("subject", listOf(), realmOther), INSTITUTION, STUDENT, "operator payment") })
    }

    @Test
    fun missingTrustConfigurationIsRejected() {
        assertThrows(IllegalArgumentException::class.java, { FinanceAuthorization("", "finance", "authenticator-backed") })
        assertThrows(IllegalArgumentException::class.java, { FinanceAuthorization("https://issuer.test", null, "authenticator-backed") })
        assertThrows(IllegalArgumentException::class.java, { FinanceAuthorization("https://issuer.test", "finance", "") })
    }

    @Test
    fun malformedIdentityAndMissingOwnershipFailClosed() {
        val nameless = (Proxy.newProxyInstance(Authentication::class.java.classLoader,
                arrayOf(Authentication::class.java), { proxy, method, args -> null }) as Authentication)
        assertThrows(FinanceException::class.java, { authorization.requireInstitution(nameless, INSTITUTION) })
        for (name in listOf("", " ")) {
            assertThrows(FinanceException::class.java, { authorization.requireInstitution(
                    Authentication.build(name, claims()), INSTITUTION) })
        }
        val claims = claims()
        claims.put("aud", listOf("another"))
        assertThrows(FinanceException::class.java, { authorization.requireInstitution(
                Authentication.build("subject", claims), INSTITUTION) })
        assertThrows(FinanceException::class.java, { authorization.requireOperator(
                actor(listOf("finance.operator")), INSTITUTION, null) })
        assertThrows(FinanceException::class.java, { authorization.requireStudentOwner(
                actor(listOf("student")), INSTITUTION, null) })
        assertThrows(IllegalArgumentException::class.java, { FinanceAuthorization(null, "finance", "source") })
        assertThrows(IllegalArgumentException::class.java, { FinanceAuthorization("issuer", " ", "source") })
        assertThrows(IllegalArgumentException::class.java, { FinanceAuthorization("issuer", "finance", null) })
    }

    private fun actor(roles: List<String>): Authentication {
        return Authentication.build("subject", roles, claims())
    }

    private fun claims(): MutableMap<String, Any> {
        return HashMap(mapOf("iss" to "https://issuer.test", "sub" to "subject", "aud" to "finance", "institution_id" to INSTITUTION.toString(), "mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "authenticator-backed", "payment_adapter" to "local", "student_id" to STUDENT.toString()))
    }
}
