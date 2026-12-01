package com.subhrodip.placementportal.audit.privacy;

import io.micronaut.http.HttpStatus;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.lang.reflect.Method;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class PrivacyRuntimeDependencyFailureTest {
    @Test
    void everyDatabaseOperationFailsClosedWhenConnectionIsUnavailable() {
        PrivacyRuntimeService service = new PrivacyRuntimeService(failingDataSource(), Clock.systemUTC(), "keycloak");
        UUID institution = UUID.randomUUID();
        UUID challenge = UUID.randomUUID();
        Authentication subject = Authentication.build("subject", List.of(), Map.of(
                "iss", "https://issuer.example", "privacy_subject_verified", "true",
                "institution_id", institution.toString(), "privacy_challenge_id", challenge.toString(),
                "privacy_verification_expires_at", Instant.now().plusSeconds(3600).toString()));
        Authentication admin = Authentication.build("admin", List.of("platform-super-admin"), Map.of(
                "iss", "https://issuer.example", "mfa_assurance", "MFA_RECENT",
                "mfa_assurance_source", "keycloak"));
        UUID request = UUID.randomUUID();
        assertUnavailable(() -> service.verify(new PrivacyDtos.VerificationCommand(institution, challenge),
                "verify-db", subject, UUID.randomUUID()));
        assertUnavailable(() -> service.submit(PrivacyOperations.RequestType.ACCESS,
                new PrivacyDtos.RequestCommand(institution, UUID.randomUUID()), "submit-db", subject,
                UUID.randomUUID()));
        assertUnavailable(() -> service.status(request, subject, UUID.randomUUID()));
        assertUnavailable(() -> service.withdrawConsent(new PrivacyDtos.ConsentWithdrawalCommand(
                institution, UUID.randomUUID(), "placement"), subject, "withdraw-db", UUID.randomUUID()));
        assertUnavailable(() -> service.decide(request, true, new PrivacyDtos.AdminCommand(institution), admin,
                "review", UUID.randomUUID(), "decide-db"));
        assertUnavailable(() -> service.export(request, new PrivacyDtos.ExportCommand(institution, "JSON"), admin,
                "review", "export-db", UUID.randomUUID()));
        assertUnavailable(() -> service.download(request, UUID.randomUUID(), "capability", subject,
                UUID.randomUUID()));
        assertUnavailable(() -> service.governance("privacy-holds",
                new PrivacyDtos.GovernanceCommand(institution, Map.of()), admin, "review", "governance-db",
                UUID.randomUUID()));
    }

    @Test
    void malformedAndUntrustedPrincipalClaimsFailClosed() {
        PrivacyRuntimeService service = new PrivacyRuntimeService(null, Clock.systemUTC(), "keycloak");
        UUID institution = UUID.randomUUID();
        assertStatus(HttpStatus.UNAUTHORIZED, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                new PrivacyDtos.RequestCommand(institution, UUID.randomUUID()), "missing-auth", null,
                UUID.randomUUID()));
        Authentication noIssuer = Authentication.build("subject", List.of(), Map.of());
        assertStatus(HttpStatus.UNAUTHORIZED, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                new PrivacyDtos.RequestCommand(institution, UUID.randomUUID()), "missing-issuer", noIssuer,
                UUID.randomUUID()));
        Authentication blankName = Authentication.build("", List.of(), Map.of("iss", "https://issuer.example"));
        assertStatus(HttpStatus.UNAUTHORIZED, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                new PrivacyDtos.RequestCommand(institution, UUID.randomUUID()), "blank-name", blankName,
                UUID.randomUUID()));
        Authentication nullName = Authentication.build(null, List.of(), Map.of("iss", "https://issuer.example"));
        assertStatus(HttpStatus.UNAUTHORIZED, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                new PrivacyDtos.RequestCommand(institution, UUID.randomUUID()), "null-name", nullName,
                UUID.randomUUID()));
        Authentication blankIssuer = Authentication.build("subject", List.of(), Map.of("iss", " "));
        assertStatus(HttpStatus.UNAUTHORIZED, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                new PrivacyDtos.RequestCommand(institution, UUID.randomUUID()), "blank-issuer", blankIssuer,
                UUID.randomUUID()));
        Authentication noInstitution = Authentication.build("subject", List.of(), Map.of(
                "iss", "https://issuer.example", "privacy_subject_verified", "true"));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                new PrivacyDtos.RequestCommand(institution, UUID.randomUUID()), "missing-institution",
                noInstitution, UUID.randomUUID()));
        Authentication wrongMfa = Authentication.build("admin", List.of("platform-super-admin"), Map.of(
                "iss", "https://issuer.example", "mfa_assurance", "MFA_RECENT",
                "mfa_assurance_source", "other"));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-holds",
                new PrivacyDtos.GovernanceCommand(institution, Map.of()), wrongMfa, "review", "wrong-mfa",
                UUID.randomUUID()));
        Authentication missingMfaSource = Authentication.build("admin", List.of("platform-super-admin"), Map.of(
                "iss", "https://issuer.example", "mfa_assurance", "MFA_RECENT"));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-holds",
                new PrivacyDtos.GovernanceCommand(institution, Map.of()), missingMfaSource, "review", "missing-mfa-source",
                UUID.randomUUID()));
        UUID challenge = UUID.randomUUID();
        Authentication staleProof = Authentication.build("subject", List.of(), Map.of(
                "iss", "https://issuer.example", "institution_id", institution.toString(),
                "privacy_subject_verified", "true", "privacy_challenge_id", challenge.toString(),
                "privacy_verification_expires_at", Instant.now().minusSeconds(1).toString()));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.verify(
                new PrivacyDtos.VerificationCommand(institution, challenge), "stale-proof", staleProof,
                UUID.randomUUID()));
        Authentication wrongChallenge = Authentication.build("subject", List.of(), Map.of(
                "iss", "https://issuer.example", "institution_id", institution.toString(),
                "privacy_subject_verified", "true", "privacy_challenge_id", UUID.randomUUID().toString(),
                "privacy_verification_expires_at", Instant.now().plusSeconds(3600).toString()));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.verify(
                new PrivacyDtos.VerificationCommand(institution, challenge), "wrong-proof", wrongChallenge,
                UUID.randomUUID()));
    }

    @Test
    void validatesEveryCommandShapeBeforeDatabaseAccess() {
        PrivacyRuntimeService service = new PrivacyRuntimeService(null, Clock.systemUTC(), "keycloak");
        new PrivacyRuntimeService(null, Clock.systemUTC(), null);
        UUID institution = UUID.randomUUID();
        UUID challenge = UUID.randomUUID();
        Authentication subject = Authentication.build("subject", List.of(), Map.of(
                "iss", "https://issuer.example", "institution_id", institution.toString(),
                "privacy_subject_verified", "true", "privacy_challenge_id", challenge.toString(),
                "privacy_verification_expires_at", Instant.now().plusSeconds(3600).toString()));
        Authentication realmAdmin = Authentication.build("admin", List.of(), Map.of(
                "iss", "https://issuer.example", "realm_access", Map.of("roles", List.of("platform-super-admin")),
                "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", "keycloak"));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.verify(null, null, subject, UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.verify(
                new PrivacyDtos.VerificationCommand(institution, null), "verify-shape", subject, UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.verify(
                new PrivacyDtos.VerificationCommand(institution, challenge), "short", subject, UUID.randomUUID()));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.submit(null, null, null, subject,
                UUID.randomUUID()));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                new PrivacyDtos.RequestCommand(null, UUID.randomUUID()), "submit-shape", subject, UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                new PrivacyDtos.RequestCommand(institution, null), "submit-shape-2", subject, UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                new PrivacyDtos.RequestCommand(institution, UUID.randomUUID()), "short", subject, UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.withdrawConsent(null, subject, null,
                UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.withdrawConsent(
                new PrivacyDtos.ConsentWithdrawalCommand(institution, null, "p"), subject, "withdraw-shape",
                UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.decide(UUID.randomUUID(), true,
                new PrivacyDtos.AdminCommand(institution), realmAdmin, "reason", UUID.randomUUID(), "short"));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.export(UUID.randomUUID(), null, realmAdmin,
                "reason", "export-shape", UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.export(UUID.randomUUID(),
                new PrivacyDtos.ExportCommand(institution, null), realmAdmin, "reason", "export-shape-2",
                UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.export(UUID.randomUUID(),
                new PrivacyDtos.ExportCommand(institution, "XML"), realmAdmin, "reason", "export-shape-3",
                UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.export(UUID.randomUUID(),
                new PrivacyDtos.ExportCommand(institution, "JSON"), realmAdmin, "reason", null,
                UUID.randomUUID()));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-holds", null, realmAdmin,
                "reason", "governance-shape", UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-holds",
                new PrivacyDtos.GovernanceCommand(institution, Map.of()), realmAdmin, "reason", null,
                UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.governance("privacy-holds",
                new PrivacyDtos.GovernanceCommand(institution, Map.of()), realmAdmin, "reason", "short",
                UUID.randomUUID()));
    }

    @Test
    void validatesEveryClaimAndBoundaryBeforeDatabaseAccess() {
        PrivacyRuntimeService service = new PrivacyRuntimeService(null, Clock.systemUTC(), "keycloak");
        UUID institution = UUID.randomUUID();
        UUID challenge = UUID.randomUUID();
        Authentication subject = Authentication.build("subject", List.of(), Map.of(
                "iss", "https://issuer.example", "institution_id", institution.toString(),
                "privacy_subject_verified", "true", "privacy_challenge_id", challenge.toString(),
                "privacy_verification_expires_at", Instant.now().plusSeconds(3600).toString()));
        String tooLong = "x".repeat(129);
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.verify(
                new PrivacyDtos.VerificationCommand(null, challenge), "verify-boundary", subject, UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.verify(
                new PrivacyDtos.VerificationCommand(institution, challenge), null, subject, UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.verify(
                new PrivacyDtos.VerificationCommand(institution, challenge), tooLong, subject, UUID.randomUUID()));
        Authentication invalidInstitution = Authentication.build("subject", List.of(), Map.of(
                "iss", "https://issuer.example", "institution_id", "not-a-uuid",
                "privacy_subject_verified", "true", "privacy_challenge_id", challenge.toString(),
                "privacy_verification_expires_at", Instant.now().plusSeconds(3600).toString()));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.verify(
                new PrivacyDtos.VerificationCommand(institution, challenge), "verify-invalid-scope", invalidInstitution,
                UUID.randomUUID()));
        Authentication falseProof = Authentication.build("subject", List.of(), Map.of(
                "iss", "https://issuer.example", "institution_id", institution.toString(),
                "privacy_subject_verified", "false", "privacy_challenge_id", challenge.toString(),
                "privacy_verification_expires_at", Instant.now().plusSeconds(3600).toString()));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.verify(
                new PrivacyDtos.VerificationCommand(institution, challenge), "verify-false-proof", falseProof,
                UUID.randomUUID()));
        Authentication missingChallengeProof = Authentication.build("subject", List.of(), Map.of(
                "iss", "https://issuer.example", "institution_id", institution.toString(),
                "privacy_subject_verified", "true", "privacy_verification_expires_at",
                Instant.now().plusSeconds(3600).toString()));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.verify(
                new PrivacyDtos.VerificationCommand(institution, challenge), "verify-missing-challenge", missingChallengeProof,
                UUID.randomUUID()));
        Authentication malformedExpiry = Authentication.build("subject", List.of(), Map.of(
                "iss", "https://issuer.example", "institution_id", institution.toString(),
                "privacy_subject_verified", "true", "privacy_challenge_id", challenge.toString(),
                "privacy_verification_expires_at", "bad-time"));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.verify(
                new PrivacyDtos.VerificationCommand(institution, challenge), "verify-bad-expiry", malformedExpiry,
                UUID.randomUUID()));
        Authentication missingExpiry = Authentication.build("subject", List.of(), Map.of(
                "iss", "https://issuer.example", "institution_id", institution.toString(),
                "privacy_subject_verified", "true", "privacy_challenge_id", challenge.toString()));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.verify(
                new PrivacyDtos.VerificationCommand(institution, challenge), "verify-missing-expiry", missingExpiry,
                UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.submit(null,
                new PrivacyDtos.RequestCommand(institution, challenge), "submit-type", subject, UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                new PrivacyDtos.RequestCommand(institution, challenge), tooLong, subject, UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.submit(PrivacyOperations.RequestType.ACCESS,
                new PrivacyDtos.RequestCommand(institution, challenge), null, subject, UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.withdrawConsent(
                new PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), " "), subject,
                "withdraw-blank-purpose", UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.withdrawConsent(
                new PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), "purpose"), subject,
                tooLong, UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.withdrawConsent(
                new PrivacyDtos.ConsentWithdrawalCommand(null, UUID.randomUUID(), "purpose"), subject,
                "withdraw-null-institution", UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.withdrawConsent(
                new PrivacyDtos.ConsentWithdrawalCommand(institution, null, "purpose"), subject,
                "withdraw-null-consent", UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.withdrawConsent(
                new PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), null), subject,
                "withdraw-null-purpose", UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.withdrawConsent(
                new PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), "purpose"), subject,
                null, UUID.randomUUID()));
        Authentication noRoles = Authentication.build("admin", List.of(), Map.of(
                "iss", "https://issuer.example", "mfa_assurance", "MFA_RECENT",
                "mfa_assurance_source", "keycloak"));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-holds",
                new PrivacyDtos.GovernanceCommand(institution, Map.of()), noRoles, "reason", "admin-role",
                UUID.randomUUID()));
        Authentication badSource = Authentication.build("admin", List.of("platform-super-admin"), Map.of(
                "iss", "https://issuer.example", "mfa_assurance", "MFA_RECENT",
                "mfa_assurance_source", "other"));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-holds",
                new PrivacyDtos.GovernanceCommand(institution, Map.of()), badSource, "reason", "admin-source",
                UUID.randomUUID()));
        Authentication noReasonAdmin = Authentication.build("admin", List.of("platform-super-admin"), Map.of(
                "iss", "https://issuer.example", "mfa_assurance", "MFA_RECENT",
                "mfa_assurance_source", "keycloak"));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-holds",
                new PrivacyDtos.GovernanceCommand(institution, Map.of()), noReasonAdmin, " ", "admin-reason",
                UUID.randomUUID()));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-holds",
                new PrivacyDtos.GovernanceCommand(institution, Map.of()), noReasonAdmin, null, "admin-null-reason",
                UUID.randomUUID()));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-holds",
                new PrivacyDtos.GovernanceCommand(null, Map.of()), noReasonAdmin, "reason", "admin-scope",
                UUID.randomUUID()));
        Authentication malformedRoles = Authentication.build("admin", List.of(), Map.of(
                "iss", "https://issuer.example", "realm_access", Map.of("permissions", List.of("x")),
                "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", "keycloak"));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-holds",
                new PrivacyDtos.GovernanceCommand(institution, Map.of()), malformedRoles, "reason", "admin-roles",
                UUID.randomUUID()));
        PrivacyRuntimeService unconfigured = new PrivacyRuntimeService(null, Clock.systemUTC(), "");
        Authentication blankSourceAdmin = Authentication.build("admin", List.of("platform-super-admin"), Map.of(
                "iss", "https://issuer.example", "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", ""));
        assertStatus(HttpStatus.FORBIDDEN, () -> unconfigured.governance("privacy-holds",
                new PrivacyDtos.GovernanceCommand(institution, Map.of()), blankSourceAdmin, "reason", "blank-source",
                UUID.randomUUID()));
        Authentication nonAdminRealm = Authentication.build("admin", List.of(), Map.of(
                "iss", "https://issuer.example", "realm_access", Map.of("roles", List.of("other")),
                "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", "keycloak"));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.governance("privacy-holds",
                new PrivacyDtos.GovernanceCommand(institution, Map.of()), nonAdminRealm, "reason", "non-admin-realm",
                UUID.randomUUID()));
        try {
            Method constantTime = PrivacyRuntimeService.class.getDeclaredMethod("constantTime", String.class, String.class);
            constantTime.setAccessible(true);
            assertEquals(false, constantTime.invoke(null, "capability", null));
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError(exception);
        }
    }

    @Test
    void rejectsRemainingAdminAndWithdrawalBoundaryShapes() {
        PrivacyRuntimeService service = new PrivacyRuntimeService(failingDataSource(), "keycloak",
                new UnavailablePrivateArtifactStore());
        UUID institution = UUID.randomUUID();
        Authentication admin = Authentication.build("admin", List.of("platform-super-admin"), Map.of(
                "iss", "https://issuer.example", "mfa_assurance", "MFA_RECENT",
                "mfa_assurance_source", "keycloak"));
        assertStatus(HttpStatus.FORBIDDEN, () -> service.decide(UUID.randomUUID(), true, null,
                admin, "review", UUID.randomUUID(), "decision-key"));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.decide(UUID.randomUUID(), true,
                new PrivacyDtos.AdminCommand(institution), admin, "review", UUID.randomUUID(), null));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.export(UUID.randomUUID(),
                new PrivacyDtos.ExportCommand(institution, "JSON"), admin, "review", "short", UUID.randomUUID()));
        assertStatus(HttpStatus.UNPROCESSABLE_ENTITY, () -> service.withdrawConsent(
                new PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), "purpose"), admin,
                "short", UUID.randomUUID()));
    }

    @Test
    void consentWithdrawalRequiresCurrentTokenInstitutionScope() {
        PrivacyRuntimeService service = new PrivacyRuntimeService(failingDataSource(), Clock.systemUTC(), "keycloak");
        UUID institution = UUID.randomUUID();
        for (Map<String, Object> claims : List.of(
                Map.<String, Object>of("iss", "issuer"),
                Map.<String, Object>of("iss", "issuer", "institution_id", UUID.randomUUID().toString()))) {
            Authentication subject = Authentication.build("subject", List.of(), claims);
            assertStatus(HttpStatus.FORBIDDEN, () -> service.withdrawConsent(
                    new PrivacyDtos.ConsentWithdrawalCommand(institution, UUID.randomUUID(), "purpose"),
                    subject, "withdraw-scope", UUID.randomUUID()));
        }
    }

    private static DataSource failingDataSource() {
        return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
                    if ("getConnection".equals(method.getName())) {
                        throw new SQLException("database unavailable");
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static void assertUnavailable(Executable action) {
        assertStatus(HttpStatus.SERVICE_UNAVAILABLE, action);
    }

    private static void assertStatus(HttpStatus expected, Executable action) {
        PrivacyRuntimeException exception = assertThrows(PrivacyRuntimeException.class, action);
        assertEquals(expected, exception.status());
    }
}
