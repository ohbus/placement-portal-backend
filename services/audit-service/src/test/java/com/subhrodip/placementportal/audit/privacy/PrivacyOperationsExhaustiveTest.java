package com.subhrodip.placementportal.audit.privacy;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class PrivacyOperationsExhaustiveTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void validatesPoliciesScopesAndRequests() {
        assertThrows(IllegalArgumentException.class, () -> new PrivacyOperations.Policy(null, "p", "l", "n", "r", false, false));
        assertThrows(IllegalArgumentException.class, () -> new PrivacyOperations.Policy("", "p", "l", "n", "r", false, false));
        assertThrows(IllegalArgumentException.class, () -> new PrivacyOperations.Policy("i", null, "l", "n", "r", false, false));
        assertThrows(IllegalArgumentException.class, () -> new PrivacyOperations.Policy("i", "", "l", "n", "r", false, false));
        assertThrows(IllegalArgumentException.class, () -> new PrivacyOperations.Policy("i", "p", null, "n", "r", false, false));
        assertThrows(IllegalArgumentException.class, () -> new PrivacyOperations.Policy("i", "p", "", "n", "r", false, false));
        assertThrows(IllegalArgumentException.class, () -> new PrivacyOperations.Policy("i", "p", "l", null, "r", false, false));
        assertThrows(IllegalArgumentException.class, () -> new PrivacyOperations.Policy("i", "p", "l", "", "r", false, false));
        assertThrows(IllegalArgumentException.class, () -> new PrivacyOperations.Policy("i", "p", "l", "n", null, false, false));
        assertThrows(IllegalArgumentException.class, () -> new PrivacyOperations.Policy("i", "p", "l", "n", "", false, false));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> fixture().registerPersonalData(
                "owner", INSTITUTION, "subject", "missing", Set.of(), Map.of()));
        PrivacyOperations operations = fixture();
        assertThrows(IllegalArgumentException.class, () -> operations.registerPersonalData(
                null, INSTITUTION, "subject", "default", Set.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> operations.registerPersonalData(
                "owner", null, "subject", "default", Set.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> operations.registerPersonalData(
                "owner", INSTITUTION, "", "default", Set.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> operations.registerPersonalData(
                " ", INSTITUTION, "subject-null", "default", Set.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> operations.registerPersonalData(
                "owner", INSTITUTION, null, "default", Set.of(), Map.of()));
        operations.registerPersonalData("owner", INSTITUTION, "subject", "default", Set.of(), Map.of());
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.registerPersonalData(
                "owner2", UUID.randomUUID(), "subject", "default", Set.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> operations.submit(null));
        assertThrows(IllegalArgumentException.class, () -> operations.submit(new PrivacyOperations.RequestCommand(
                " ", PrivacyOperations.RequestType.ACCESS, INSTITUTION, "subject", PrivacyOperations.Verification.SUBJECT_VERIFIED)));
        assertThrows(IllegalArgumentException.class, () -> operations.submit(new PrivacyOperations.RequestCommand(
                null, PrivacyOperations.RequestType.ACCESS, INSTITUTION, "subject", PrivacyOperations.Verification.SUBJECT_VERIFIED)));
        assertThrows(IllegalArgumentException.class, () -> operations.submit(new PrivacyOperations.RequestCommand(
                "key", null, INSTITUTION, "subject", PrivacyOperations.Verification.SUBJECT_VERIFIED)));
        assertThrows(IllegalArgumentException.class, () -> operations.submit(new PrivacyOperations.RequestCommand(
                "key", PrivacyOperations.RequestType.ACCESS, null, "subject", PrivacyOperations.Verification.SUBJECT_VERIFIED)));
        assertThrows(IllegalArgumentException.class, () -> operations.submit(new PrivacyOperations.RequestCommand(
                "key", PrivacyOperations.RequestType.ACCESS, INSTITUTION, "", PrivacyOperations.Verification.SUBJECT_VERIFIED)));
        assertThrows(IllegalArgumentException.class, () -> operations.submit(new PrivacyOperations.RequestCommand(
                null, PrivacyOperations.RequestType.ACCESS, INSTITUTION, "subject", PrivacyOperations.Verification.SUBJECT_VERIFIED)));
        assertThrows(IllegalArgumentException.class, () -> operations.submit(new PrivacyOperations.RequestCommand(
                "key-null-subject", PrivacyOperations.RequestType.ACCESS, INSTITUTION, null,
                PrivacyOperations.Verification.SUBJECT_VERIFIED)));
        assertThrows(IllegalArgumentException.class, () -> operations.submit(new PrivacyOperations.RequestCommand(
                "key", PrivacyOperations.RequestType.ACCESS, INSTITUTION, "subject", null)));
        var first = operations.submit(command("key", PrivacyOperations.RequestType.ACCESS, "subject"));
        assertEquals(first.requestId(), operations.submit(command("key", PrivacyOperations.RequestType.ACCESS, "subject")).requestId());
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.submit(
                new PrivacyOperations.RequestCommand("other-key", PrivacyOperations.RequestType.ACCESS,
                        UUID.randomUUID(), "subject", PrivacyOperations.Verification.SUBJECT_VERIFIED)));
    }

    @Test
    void coversApprovalRejectionAndExports() {
        PrivacyOperations operations = fixture();
        PrivacyOperations.Admin admin = new PrivacyOperations.Admin("admin", true, true, "review");
        PrivacyOperations.Admin noRole = new PrivacyOperations.Admin("admin", false, true, "review");
        PrivacyOperations.Admin noMfa = new PrivacyOperations.Admin("admin", true, false, "review");
        PrivacyOperations.Admin noReason = new PrivacyOperations.Admin("admin", true, true, " ");
        PrivacyOperations.Admin nullReason = new PrivacyOperations.Admin("admin", true, true, null);
        assertThrows(PrivacyOperations.PrivacyException.class, noRole::requireApprovalAuthority);
        assertThrows(PrivacyOperations.PrivacyException.class, noMfa::requireApprovalAuthority);
        assertThrows(PrivacyOperations.PrivacyException.class, noReason::requireApprovalAuthority);
        assertThrows(PrivacyOperations.PrivacyException.class, nullReason::requireApprovalAuthority);
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.approve(UUID.randomUUID(), admin));
        var access = operations.submit(command("access", PrivacyOperations.RequestType.ACCESS, "subject"));
        assertEquals(PrivacyOperations.RequestStatus.APPROVED, operations.approve(access.requestId(), admin).status());
        assertEquals(PrivacyOperations.RequestStatus.APPROVED, operations.approve(access.requestId(), admin).status());
        operations.registerPersonalData("owner", INSTITUTION, "subject", "default", Set.of("field"),
                Map.of("field", "value"));
        var artifact = operations.createExport(access.requestId(), PrivacyOperations.ExportFormat.JSON, admin, "export");
        assertEquals(artifact.artifactId(), operations.createExport(access.requestId(), PrivacyOperations.ExportFormat.JSON, admin, "export").artifactId());
        assertTrue(operations.download(artifact, artifact.downloadCapability()).contains("owner"));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.download(null, "x"));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.download(artifact, "x"));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> new PrivacyOperations(CLOCK)
                .download(artifact, artifact.downloadCapability()));
        PrivacyOperations expiredOperations = fixture();
        var expiredRequest = expiredOperations.submit(command("expired", PrivacyOperations.RequestType.ACCESS, "subject"));
        expiredOperations.approve(expiredRequest.requestId(), admin);
        var expiredArtifact = expiredOperations.createExport(expiredRequest.requestId(), PrivacyOperations.ExportFormat.JSON,
                admin, "expired-export");
        assertThrows(PrivacyOperations.PrivacyException.class, () -> new PrivacyOperations(Clock.offset(CLOCK, Duration.ofMinutes(16)))
                .download(expiredArtifact, expiredArtifact.downloadCapability()));
        var rejected = operations.submit(command("reject", PrivacyOperations.RequestType.ACCESS, "other"));
        assertEquals(PrivacyOperations.RequestStatus.REJECTED, operations.reject(rejected.requestId(), admin).status());
        assertEquals(PrivacyOperations.RequestStatus.REJECTED, operations.reject(rejected.requestId(), admin).status());
        var restricted = operations.submit(command("restricted", PrivacyOperations.RequestType.RESTRICTION, "subject"));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.createExport(restricted.requestId(),
                PrivacyOperations.ExportFormat.CSV, admin, "restricted-export"));
        var portability = operations.submit(command("portability", PrivacyOperations.RequestType.PORTABILITY, "subject"));
        operations.approve(portability.requestId(), admin);
        var csv = operations.createExport(portability.requestId(), PrivacyOperations.ExportFormat.CSV, admin, "csv");
        assertTrue(operations.download(csv, csv.downloadCapability()).startsWith("owner,field,value"));
    }

    @Test
    void coversRectificationRestrictionConsentAndErasure() {
        PrivacyOperations operations = fixture();
        PrivacyOperations.Admin admin = new PrivacyOperations.Admin("admin", true, true, "review");
        operations.registerPersonalData("owner", INSTITUTION, "subject", "default", Set.of("kept"),
                Map.of("kept", "value", "removed", "secret"));
        var rectification = operations.submit(command("rectify", PrivacyOperations.RequestType.RECTIFICATION, "subject"));
        operations.approve(rectification.requestId(), admin);
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.rectify(rectification.requestId(),
                Map.of(), Set.of("kept"), admin));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.rectify(rectification.requestId(),
                Map.of("secret", "x"), Set.of("kept"), admin));
        operations.rectify(rectification.requestId(), Map.of("kept", "new"), Set.of("kept"), admin);
        var wrongRectification = operations.submit(command("wrong-rectify", PrivacyOperations.RequestType.ACCESS, "subject"));
        operations.approve(wrongRectification.requestId(), admin);
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.rectify(wrongRectification.requestId(),
                Map.of("kept", "x"), Set.of("kept"), admin));
        var objection = operations.submit(command("objection", PrivacyOperations.RequestType.OBJECTION, "subject"));
        operations.approve(objection.requestId(), admin);
        operations.restrict(objection.requestId(), admin);
        var wrongRestriction = operations.submit(command("wrong-restrict", PrivacyOperations.RequestType.ACCESS, "subject"));
        operations.approve(wrongRestriction.requestId(), admin);
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.restrict(wrongRestriction.requestId(), admin));
        assertFalse(operations.optionalProcessingAllowed("subject"));
        assertFalse(operations.optionalProcessingAllowed("unknown"));
        var consent = operations.submit(command("consent", PrivacyOperations.RequestType.CONSENT_WITHDRAWAL, "subject"));
        operations.approve(consent.requestId(), admin);
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.withdrawConsent(objection.requestId(), admin));
        operations.grantConsent("subject", "analytics", INSTITUTION);
        operations.withdrawConsent(consent.requestId(), admin);
        assertFalse(operations.optionalProcessingAllowed("subject"));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.grantConsent("subject", "", INSTITUTION));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.grantConsent(null, "p", INSTITUTION));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.grantConsent("subject", null, INSTITUTION));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.grantConsent("unknown", "p", INSTITUTION));

        var erasure = operations.submit(command("erase", PrivacyOperations.RequestType.ERASURE, "subject"));
        operations.approve(erasure.requestId(), admin);
        PrivacyOperations.ErasureOutcome outcome = operations.erase(erasure.requestId(), admin);
        assertEquals(PrivacyOperations.RequestStatus.COMPLETED, outcome.status());
        assertNotNull(outcome.tombstoneIds());
        var blocked = operations.submit(command("erase-blocked", PrivacyOperations.RequestType.ERASURE, "subject"));
        operations.approve(blocked.requestId(), admin);
        operations.applyHold("subject", INSTITUTION, admin, "hold");
        assertEquals(PrivacyOperations.RequestStatus.BLOCKED, operations.erase(blocked.requestId(), admin).status());
        operations.releaseHold("subject", INSTITUTION, admin);
        UUID sameHold = operations.applyHold("subject", INSTITUTION, admin, "hold-2");
        assertEquals(sameHold, operations.applyHold("subject", INSTITUTION, admin, "hold-3"));
        operations.releaseHold("unknown", INSTITUTION, admin);
        var wrongErasure = operations.submit(command("wrong-erase", PrivacyOperations.RequestType.ACCESS, "subject"));
        operations.approve(wrongErasure.requestId(), admin);
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.erase(wrongErasure.requestId(), admin));
    }

    @Test
    void coversTransferBreachAndTimeBranches() {
        PrivacyOperations operations = fixture();
        PrivacyOperations.Admin admin = new PrivacyOperations.Admin("admin", true, true, "review");
        UUID transferId = UUID.randomUUID();
        PrivacyOperations.Transfer valid = new PrivacyOperations.Transfer(transferId, PrivacyOperations.Region.IN,
                PrivacyOperations.Region.EU, "purpose", "basis", List.of("scc"),
                Instant.parse("2026-01-02T00:00:00Z"), null);
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.approveTransfer(null, admin));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.approveTransfer(
                new PrivacyOperations.Transfer(transferId, PrivacyOperations.Region.IN, PrivacyOperations.Region.IN,
                        "p", "b", List.of("s"), valid.expiresAt(), null), admin));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.approveTransfer(
                new PrivacyOperations.Transfer(transferId, PrivacyOperations.Region.IN, PrivacyOperations.Region.EU,
                        "", "b", List.of("s"), valid.expiresAt(), null), admin));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.approveTransfer(
                new PrivacyOperations.Transfer(transferId, PrivacyOperations.Region.IN, PrivacyOperations.Region.EU,
                        "p", "", List.of("s"), valid.expiresAt(), null), admin));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.approveTransfer(
                new PrivacyOperations.Transfer(transferId, PrivacyOperations.Region.IN, PrivacyOperations.Region.EU,
                        "p", "b", List.of(), valid.expiresAt(), null), admin));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.approveTransfer(
                new PrivacyOperations.Transfer(transferId, PrivacyOperations.Region.IN, PrivacyOperations.Region.EU,
                        "p", "b", List.of("s"), Instant.parse("2025-01-01T00:00:00Z"), null), admin));
        PrivacyOperations.Transfer approved = operations.approveTransfer(valid, admin);
        assertEquals("admin", approved.approvedBy());
        assertTrue(operations.canTransfer(transferId, PrivacyOperations.Region.IN, PrivacyOperations.Region.EU));
        assertFalse(operations.canTransfer(transferId, PrivacyOperations.Region.EU, PrivacyOperations.Region.IN));
        assertFalse(operations.canTransfer(transferId, PrivacyOperations.Region.IN, PrivacyOperations.Region.IN));
        assertFalse(operations.canTransfer(UUID.randomUUID(), PrivacyOperations.Region.IN, PrivacyOperations.Region.EU));
        PrivacyOperations.Transfer expiresNow = new PrivacyOperations.Transfer(UUID.randomUUID(),
                PrivacyOperations.Region.IN, PrivacyOperations.Region.EU, "p", "b", List.of("s"),
                CLOCK.instant(), null);
        operations.approveTransfer(expiresNow, admin);
        assertFalse(operations.canTransfer(expiresNow.transferId(), expiresNow.from(), expiresNow.to()));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.registerBreach(null, admin));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.registerBreach(
                new PrivacyOperations.Breach(UUID.randomUUID(), CLOCK.instant(), "high", "", CLOCK.instant(), "notify",
                        "admin", List.of("e")), admin));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.registerBreach(
                new PrivacyOperations.Breach(UUID.randomUUID(), CLOCK.instant(), "high", "scope", CLOCK.instant(),
                        "notify", "admin", List.of()), admin));
        assertNotNull(operations.registerBreach(new PrivacyOperations.Breach(UUID.randomUUID(), CLOCK.instant(), "high",
                "scope", CLOCK.instant(), "notify", "admin", List.of("e")), admin));
        assertTrue(operations.auditEntries().size() > 0);
    }

    @Test
    void coversSelfCheckAssertionFailurePath() {
        assertThrows(AssertionError.class, () -> PrivacyOperationsSelfTest.expectFailure(() -> {
        }));
        PrivacyOperationsSelfTest.main(new String[0]);
    }

    @Test
    void rejectsWrongExportAndConsentTypesAndFiltersSubjectRecords() throws Exception {
        PrivacyOperations operations = fixture();
        new PrivacyOperations();
        PrivacyOperations.Admin admin = new PrivacyOperations.Admin("admin", true, true, "review");
        operations.registerPersonalData("finance", INSTITUTION, "subject", "default", Set.of(), Map.of());
        operations.registerPersonalData("finance", INSTITUTION, "other", "default", Set.of(), Map.of());
        var wrong = operations.submit(command("wrong-export", PrivacyOperations.RequestType.ERASURE, "subject"));
        operations.approve(wrong.requestId(), admin);
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.createExport(wrong.requestId(),
                PrivacyOperations.ExportFormat.JSON, admin, "export-key"));
        assertThrows(PrivacyOperations.PrivacyException.class, () -> operations.withdrawConsent(wrong.requestId(), admin));
        var records = PrivacyOperations.class.getDeclaredMethod("recordsFor", String.class, UUID.class);
        records.setAccessible(true);
        assertEquals(List.of(), records.invoke(operations, "subject", null));
        assertEquals(List.of(), records.invoke(operations, "subject", UUID.randomUUID()));
        assertEquals(1, ((List<?>) records.invoke(operations, "subject", INSTITUTION)).size());
    }

    private static PrivacyOperations fixture() {
        PrivacyOperations operations = new PrivacyOperations(CLOCK);
        operations.registerPolicy(new PrivacyOperations.Policy("default", "privacy", "legal", "v1", "short", false, false));
        return operations;
    }

    private static PrivacyOperations.RequestCommand command(String key, PrivacyOperations.RequestType type,
                                                             String subject) {
        return new PrivacyOperations.RequestCommand(key, type, INSTITUTION, subject,
                PrivacyOperations.Verification.SUBJECT_VERIFIED);
    }
}
