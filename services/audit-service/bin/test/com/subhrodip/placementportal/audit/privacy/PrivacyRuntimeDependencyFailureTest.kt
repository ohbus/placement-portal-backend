package com.subhrodip.placementportal.audit.privacy

import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.Executable
import java.lang.reflect.Proxy
import java.sql.SQLException
import java.time.Clock
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

internal class PrivacyRuntimeDependencyFailureTest {
    @Test
    fun everyDatabaseOperationFailsClosedWhenConnectionIsUnavailable() {
        val service = PrivacyRuntimeService(failingDataSource(), Clock.systemUTC(), "keycloak")
        val institution = UUID.randomUUID()
        val challenge = UUID.randomUUID()
        val subject = Authentication.build(
            "subject",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "privacy_subject_verified" to "true",
                "institution_id" to institution.toString(),
                "privacy_challenge_id" to challenge.toString(),
                "privacy_verification_expires_at" to Instant.now().plusSeconds(3600).toString(),
            ),
        )
        val admin = Authentication.build(
            "admin",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://issuer.example",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "keycloak",
            ),
        )
        val request = UUID.randomUUID()
        assertUnavailable {
            service.verify(
                PrivacyDtos.VerificationCommand(institution, challenge),
                "verify-db",
                subject,
                UUID.randomUUID(),
            )
        }
        assertUnavailable {
            service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(institution, UUID.randomUUID()),
                "submit-db",
                subject,
                UUID.randomUUID(),
            )
        }
        assertUnavailable { service.status(request, subject, UUID.randomUUID()) }
        assertUnavailable {
            service.withdrawConsent(
                PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), "placement"),
                subject,
                "withdraw-db",
                UUID.randomUUID(),
            )
        }
        assertUnavailable {
            service.decide(
                request,
                true,
                PrivacyDtos.AdminCommand(institution),
                admin,
                "review",
                UUID.randomUUID(),
                "decide-db",
            )
        }
        assertUnavailable {
            service.export(
                request,
                PrivacyDtos.ExportCommand(institution, "JSON"),
                admin,
                "review",
                "export-db",
                UUID.randomUUID(),
            )
        }
        assertUnavailable {
            service.download(request, UUID.randomUUID(), "capability", subject, UUID.randomUUID())
        }
        assertUnavailable {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()),
                admin,
                "review",
                "governance-db",
                UUID.randomUUID(),
            )
        }
    }

    @Test
    fun malformedAndUntrustedPrincipalClaimsFailClosed() {
        val service = PrivacyRuntimeService(dummyDataSource(), Clock.systemUTC(), "keycloak")
        val institution = UUID.randomUUID()
        assertStatus(HttpStatus.UNAUTHORIZED) {
            service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(institution, UUID.randomUUID()),
                "missing-auth",
                null,
                UUID.randomUUID(),
            )
        }
        val noIssuer = Authentication.build("subject", emptyList(), emptyMap())
        assertStatus(HttpStatus.UNAUTHORIZED) {
            service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(institution, UUID.randomUUID()),
                "missing-issuer",
                noIssuer,
                UUID.randomUUID(),
            )
        }
        val blankName = Authentication.build("", emptyList(), mapOf("iss" to "https://issuer.example"))
        assertStatus(HttpStatus.UNAUTHORIZED) {
            service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(institution, UUID.randomUUID()),
                "blank-name",
                blankName,
                UUID.randomUUID(),
            )
        }
        val nullName = Authentication.build(nullRef(), emptyList(), mapOf("iss" to "https://issuer.example"))
        assertStatus(HttpStatus.UNAUTHORIZED) {
            service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(institution, UUID.randomUUID()),
                "null-name",
                nullName,
                UUID.randomUUID(),
            )
        }
        val blankIssuer = Authentication.build("subject", emptyList(), mapOf("iss" to " "))
        assertStatus(HttpStatus.UNAUTHORIZED) {
            service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(institution, UUID.randomUUID()),
                "blank-issuer",
                blankIssuer,
                UUID.randomUUID(),
            )
        }
        val noInstitution = Authentication.build(
            "subject",
            emptyList(),
            mapOf("iss" to "https://issuer.example", "privacy_subject_verified" to "true"),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(institution, UUID.randomUUID()),
                "missing-institution",
                noInstitution,
                UUID.randomUUID(),
            )
        }
        val wrongMfa = Authentication.build(
            "admin",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://issuer.example",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "other",
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()),
                wrongMfa,
                "review",
                "wrong-mfa",
                UUID.randomUUID(),
            )
        }
        val missingMfaSource = Authentication.build(
            "admin",
            listOf("platform-super-admin"),
            mapOf("iss" to "https://issuer.example", "mfa_assurance" to "MFA_RECENT"),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()),
                missingMfaSource,
                "review",
                "missing-mfa-source",
                UUID.randomUUID(),
            )
        }
        val challenge = UUID.randomUUID()
        val staleProof = Authentication.build(
            "subject",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "institution_id" to institution.toString(),
                "privacy_subject_verified" to "true",
                "privacy_challenge_id" to challenge.toString(),
                "privacy_verification_expires_at" to Instant.now().minusSeconds(1).toString(),
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.verify(
                PrivacyDtos.VerificationCommand(institution, challenge),
                "stale-proof",
                staleProof,
                UUID.randomUUID(),
            )
        }
        val wrongChallenge = Authentication.build(
            "subject",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "institution_id" to institution.toString(),
                "privacy_subject_verified" to "true",
                "privacy_challenge_id" to UUID.randomUUID().toString(),
                "privacy_verification_expires_at" to Instant.now().plusSeconds(3600).toString(),
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.verify(
                PrivacyDtos.VerificationCommand(institution, challenge),
                "wrong-proof",
                wrongChallenge,
                UUID.randomUUID(),
            )
        }
    }

    @Test
    fun validatesEveryCommandShapeBeforeDatabaseAccess() {
        val service = PrivacyRuntimeService(dummyDataSource(), Clock.systemUTC(), "keycloak")
        PrivacyRuntimeService(dummyDataSource(), Clock.systemUTC(), null)
        val institution = UUID.randomUUID()
        val challenge = UUID.randomUUID()
        val subject = Authentication.build(
            "subject",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "institution_id" to institution.toString(),
                "privacy_subject_verified" to "true",
                "privacy_challenge_id" to challenge.toString(),
                "privacy_verification_expires_at" to Instant.now().plusSeconds(3600).toString(),
            ),
        )
        val realmAdmin = Authentication.build(
            "admin",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "realm_access" to mapOf("roles" to listOf("platform-super-admin")),
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "keycloak",
            ),
        )
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) { service.verify(null, null, subject, UUID.randomUUID()) }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.verify(PrivacyDtos.VerificationCommand(institution, nullRef()), "verify-shape", subject, UUID.randomUUID())
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.verify(PrivacyDtos.VerificationCommand(institution, challenge), "short", subject, UUID.randomUUID())
        }
        assertStatus(HttpStatus.FORBIDDEN) { service.submit(null, null, null, subject, UUID.randomUUID()) }
        assertStatus(HttpStatus.FORBIDDEN) {
            service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(nullRef(), UUID.randomUUID()),
                "submit-shape",
                subject,
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(institution, nullRef()),
                "submit-shape-2",
                subject,
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(institution, UUID.randomUUID()),
                "short",
                subject,
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.withdrawConsent(null, subject, null, UUID.randomUUID())
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.withdrawConsent(
                PrivacyDtos.ConsentWithdrawalCommand(institution, nullRef(), "p"),
                subject,
                "withdraw-shape",
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.decide(
                UUID.randomUUID(),
                true,
                PrivacyDtos.AdminCommand(institution),
                realmAdmin,
                "reason",
                UUID.randomUUID(),
                "short",
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.decide(
                UUID.randomUUID(),
                true,
                PrivacyDtos.AdminCommand(institution),
                realmAdmin,
                "reason",
                UUID.randomUUID(),
                "k".repeat(129),
            )
        }
        assertStatus(HttpStatus.FORBIDDEN) {
            service.export(UUID.randomUUID(), null, realmAdmin, "reason", "export-shape", UUID.randomUUID())
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.export(
                UUID.randomUUID(),
                PrivacyDtos.ExportCommand(institution, nullRef()),
                realmAdmin,
                "reason",
                "export-shape-2",
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.export(
                UUID.randomUUID(),
                PrivacyDtos.ExportCommand(institution, "XML"),
                realmAdmin,
                "reason",
                "export-shape-3",
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.export(
                UUID.randomUUID(),
                PrivacyDtos.ExportCommand(institution, "JSON"),
                realmAdmin,
                "reason",
                null,
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.export(
                UUID.randomUUID(),
                PrivacyDtos.ExportCommand(institution, "JSON"),
                realmAdmin,
                "reason",
                "k".repeat(129),
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.FORBIDDEN) {
            service.governance("privacy-holds", null, realmAdmin, "reason", "governance-shape", UUID.randomUUID())
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()),
                realmAdmin,
                "reason",
                null,
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()),
                realmAdmin,
                "reason",
                "short",
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()),
                realmAdmin,
                "reason",
                "k".repeat(129),
                UUID.randomUUID(),
            )
        }
    }

    @Test
    fun validatesEveryClaimAndBoundaryBeforeDatabaseAccess() {
        val service = PrivacyRuntimeService(dummyDataSource(), Clock.systemUTC(), "keycloak")
        val institution = UUID.randomUUID()
        val challenge = UUID.randomUUID()
        val subject = Authentication.build(
            "subject",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "institution_id" to institution.toString(),
                "privacy_subject_verified" to "true",
                "privacy_challenge_id" to challenge.toString(),
                "privacy_verification_expires_at" to Instant.now().plusSeconds(3600).toString(),
            ),
        )
        val tooLong = "x".repeat(129)
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.verify(PrivacyDtos.VerificationCommand(nullRef(), challenge), "verify-boundary", subject, UUID.randomUUID())
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.verify(PrivacyDtos.VerificationCommand(institution, challenge), null, subject, UUID.randomUUID())
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.verify(PrivacyDtos.VerificationCommand(institution, challenge), tooLong, subject, UUID.randomUUID())
        }
        val invalidInstitution = Authentication.build(
            "subject",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "institution_id" to "not-a-uuid",
                "privacy_subject_verified" to "true",
                "privacy_challenge_id" to challenge.toString(),
                "privacy_verification_expires_at" to Instant.now().plusSeconds(3600).toString(),
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.verify(
                PrivacyDtos.VerificationCommand(institution, challenge),
                "verify-invalid-scope",
                invalidInstitution,
                UUID.randomUUID(),
            )
        }
        val missingVerifiedProof = Authentication.build(
            "subject",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "institution_id" to institution.toString(),
                "privacy_challenge_id" to challenge.toString(),
                "privacy_verification_expires_at" to Instant.now().plusSeconds(3600).toString(),
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.verify(
                PrivacyDtos.VerificationCommand(institution, challenge),
                "verify-missing-verified",
                missingVerifiedProof,
                UUID.randomUUID(),
            )
        }
        val falseProof = Authentication.build(
            "subject",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "institution_id" to institution.toString(),
                "privacy_subject_verified" to "false",
                "privacy_challenge_id" to challenge.toString(),
                "privacy_verification_expires_at" to Instant.now().plusSeconds(3600).toString(),
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.verify(
                PrivacyDtos.VerificationCommand(institution, challenge),
                "verify-false-proof",
                falseProof,
                UUID.randomUUID(),
            )
        }
        val missingChallengeProof = Authentication.build(
            "subject",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "institution_id" to institution.toString(),
                "privacy_subject_verified" to "true",
                "privacy_verification_expires_at" to Instant.now().plusSeconds(3600).toString(),
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.verify(
                PrivacyDtos.VerificationCommand(institution, challenge),
                "verify-missing-challenge",
                missingChallengeProof,
                UUID.randomUUID(),
            )
        }
        val malformedExpiry = Authentication.build(
            "subject",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "institution_id" to institution.toString(),
                "privacy_subject_verified" to "true",
                "privacy_challenge_id" to challenge.toString(),
                "privacy_verification_expires_at" to "bad-time",
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.verify(
                PrivacyDtos.VerificationCommand(institution, challenge),
                "verify-bad-expiry",
                malformedExpiry,
                UUID.randomUUID(),
            )
        }
        val missingExpiry = Authentication.build(
            "subject",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "institution_id" to institution.toString(),
                "privacy_subject_verified" to "true",
                "privacy_challenge_id" to challenge.toString(),
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.verify(
                PrivacyDtos.VerificationCommand(institution, challenge),
                "verify-missing-expiry",
                missingExpiry,
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.submit(null, PrivacyDtos.RequestCommand(institution, challenge), "submit-type", subject, UUID.randomUUID())
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(institution, challenge),
                tooLong,
                subject,
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(institution, challenge),
                null,
                subject,
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.withdrawConsent(
                PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), " "),
                subject,
                "withdraw-blank-purpose",
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.withdrawConsent(
                PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), "purpose"),
                subject,
                tooLong,
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.withdrawConsent(
                PrivacyDtos.ConsentWithdrawalCommand(nullRef(), UUID.randomUUID(), "purpose"),
                subject,
                "withdraw-null-institution",
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.withdrawConsent(
                PrivacyDtos.ConsentWithdrawalCommand(institution, nullRef(), "purpose"),
                subject,
                "withdraw-null-consent",
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.withdrawConsent(
                PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), nullRef()),
                subject,
                "withdraw-null-purpose",
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.withdrawConsent(
                PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), "purpose"),
                subject,
                null,
                UUID.randomUUID(),
            )
        }
        val noRoles = Authentication.build(
            "admin",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "keycloak",
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()),
                noRoles,
                "reason",
                "admin-role",
                UUID.randomUUID(),
            )
        }
        val badSource = Authentication.build(
            "admin",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://issuer.example",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "other",
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()),
                badSource,
                "reason",
                "admin-source",
                UUID.randomUUID(),
            )
        }
        val noReasonAdmin = Authentication.build(
            "admin",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://issuer.example",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "keycloak",
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()),
                noReasonAdmin,
                " ",
                "admin-reason",
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.FORBIDDEN) {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()),
                noReasonAdmin,
                null,
                "admin-null-reason",
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.FORBIDDEN) {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(nullRef(), emptyMap<String, Any>()),
                noReasonAdmin,
                "reason",
                "admin-scope",
                UUID.randomUUID(),
            )
        }
        val malformedRoles = Authentication.build(
            "admin",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "realm_access" to mapOf("permissions" to listOf("x")),
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "keycloak",
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()),
                malformedRoles,
                "reason",
                "admin-roles",
                UUID.randomUUID(),
            )
        }
        val unconfigured = PrivacyRuntimeService(dummyDataSource(), Clock.systemUTC(), "")
        val blankSourceAdmin = Authentication.build(
            "admin",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://issuer.example",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "",
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            unconfigured.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()),
                blankSourceAdmin,
                "reason",
                "blank-source",
                UUID.randomUUID(),
            )
        }
        val nonAdminRealm = Authentication.build(
            "admin",
            emptyList(),
            mapOf(
                "iss" to "https://issuer.example",
                "realm_access" to mapOf("roles" to listOf("other")),
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "keycloak",
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(institution, emptyMap<String, Any>()),
                nonAdminRealm,
                "reason",
                "non-admin-realm",
                UUID.randomUUID(),
            )
        }
        val companionField = PrivacyRuntimeService::class.java.getDeclaredField("Companion")
        companionField.isAccessible = true
        val companion = companionField.get(null)
        val constantTime = companion.javaClass.getDeclaredMethod(
            "constantTime",
            String::class.java,
            String::class.java,
        )
        constantTime.isAccessible = true
        assertEquals(false, constantTime.invoke(companion, "capability", null))
    }

    @Test
    fun rejectsRemainingAdminAndWithdrawalBoundaryShapes() {
        val service = PrivacyRuntimeService(failingDataSource(), "keycloak", UnavailablePrivateArtifactStore())
        val institution = UUID.randomUUID()
        val admin = Authentication.build(
            "admin",
            listOf("platform-super-admin"),
            mapOf(
                "iss" to "https://issuer.example",
                "mfa_assurance" to "MFA_RECENT",
                "mfa_assurance_source" to "keycloak",
            ),
        )
        assertStatus(HttpStatus.FORBIDDEN) {
            service.decide(UUID.randomUUID(), true, null, admin, "review", UUID.randomUUID(), "decision-key")
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.decide(
                UUID.randomUUID(),
                true,
                PrivacyDtos.AdminCommand(institution),
                admin,
                "review",
                UUID.randomUUID(),
                null,
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.export(
                UUID.randomUUID(),
                PrivacyDtos.ExportCommand(institution, "JSON"),
                admin,
                "review",
                "short",
                UUID.randomUUID(),
            )
        }
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY) {
            service.withdrawConsent(
                PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), "purpose"),
                admin,
                "short",
                UUID.randomUUID(),
            )
        }
    }

    @Test
    fun consentWithdrawalRequiresCurrentTokenInstitutionScope() {
        val service = PrivacyRuntimeService(failingDataSource(), Clock.systemUTC(), "keycloak")
        val institution = UUID.randomUUID()
        for (claims in listOf(
            mapOf<String, Any>("iss" to "issuer"),
            mapOf<String, Any>("iss" to "issuer", "institution_id" to UUID.randomUUID().toString()),
        )) {
            val subject = Authentication.build("subject", emptyList(), claims)
            assertStatus(HttpStatus.FORBIDDEN) {
                service.withdrawConsent(
                    PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), "purpose"),
                    subject,
                    "withdraw-scope",
                    UUID.randomUUID(),
                )
            }
        }
    }

    private companion object {
        @Suppress("UNCHECKED_CAST")
        private fun <T> nullRef(): T = null as T

        private fun dummyDataSource(): DataSource =
            Proxy.newProxyInstance(
                DataSource::class.java.classLoader,
                arrayOf(DataSource::class.java),
            ) { _, method, _ ->
                throw UnsupportedOperationException(method.name)
            } as DataSource

        private fun failingDataSource(): DataSource =
            Proxy.newProxyInstance(
                DataSource::class.java.classLoader,
                arrayOf(DataSource::class.java),
            ) { _, method, _ ->
                if ("getConnection" == method.name) {
                    throw SQLException("database unavailable")
                }
                throw UnsupportedOperationException(method.name)
            } as DataSource

        private fun assertUnavailable(action: Executable) {
            assertStatus(HttpStatus.SERVICE_UNAVAILABLE, action)
        }

        private fun assertStatus(expected: HttpStatus, action: Executable) {
            val exception = assertThrows(PrivacyRuntimeException::class.java, action)
            assertEquals(expected, exception.status())
        }
    }
}
