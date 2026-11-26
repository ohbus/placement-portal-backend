package com.subhrodip.placementportal.audit.privacy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.subhrodip.placementportal.audit.privacy.PrivacyOperations.ExportFormat.JSON;
import static com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestStatus.BLOCKED;
import static com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestStatus.COMPLETED;
import static com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestStatus.REJECTED;
import static com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestType.ACCESS;
import static com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestType.CONSENT_WITHDRAWAL;
import static com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestType.ERASURE;
import static com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestType.RECTIFICATION;
import static com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestType.RESTRICTION;
import static com.subhrodip.placementportal.audit.privacy.PrivacyOperations.Region.EU;
import static com.subhrodip.placementportal.audit.privacy.PrivacyOperations.Region.IN;
import static com.subhrodip.placementportal.audit.privacy.PrivacyOperations.Verification.SUBJECT_VERIFIED;

/** Executable contract check; it intentionally uses synthetic data only. */
public final class PrivacyOperationsSelfTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    public static void main(String[] args) {
        PrivacyOperations operations = new PrivacyOperations(Clock.fixed(NOW, ZoneOffset.UTC));
        operations.registerPolicy(new PrivacyOperations.Policy("operational", "admissions", "contract", "notice-1", "operational-short", false, false));
        operations.registerPolicy(new PrivacyOperations.Policy("academic", "transcript", "legal-obligation", "notice-1", "academic-record", false, true));

        UUID admission = operations.registerPersonalData("admissions-student-service", INSTITUTION, "subject-1", "operational", Set.of(), Map.of("name", "Synthetic Person"));
        operations.registerPersonalData("assessment-result-service", INSTITUTION, "subject-1", "academic", Set.of("grade"), Map.of("grade", "A", "comment", "private"));
        expectFailure(() -> operations.registerPersonalData("finance-service", INSTITUTION, "subject-1", "missing", Set.of(), Map.of()));

        var access = operations.submit(new PrivacyOperations.RequestCommand("access-key", ACCESS, INSTITUTION, "subject-1", SUBJECT_VERIFIED));
        assert operations.submit(new PrivacyOperations.RequestCommand("access-key", ACCESS, INSTITUTION, "subject-1", SUBJECT_VERIFIED)).requestId().equals(access.requestId());
        expectFailure(() -> operations.submit(new PrivacyOperations.RequestCommand("cross-key", ACCESS, UUID.randomUUID(), "subject-1", SUBJECT_VERIFIED)));
        var rejected = operations.submit(new PrivacyOperations.RequestCommand("reject-key", ACCESS, INSTITUTION, "subject-1", SUBJECT_VERIFIED));
        assert operations.reject(rejected.requestId(), new PrivacyOperations.Admin("admin", true, true, "not required")).status() == REJECTED;
        expectFailure(() -> operations.approve(access.requestId(), new PrivacyOperations.Admin("admin", true, false, "reason")));
        var admin = new PrivacyOperations.Admin("admin", true, true, "privacy request review");
        operations.approve(access.requestId(), admin);
        var artifact = operations.createExport(access.requestId(), JSON, admin, "export-key");
        assert artifact.institutionId().equals(INSTITUTION);
        assert artifact.downloadCapability().length() >= 32;
        assert operations.download(artifact, artifact.downloadCapability()).contains("Synthetic Person");

        var rectify = operations.submit(new PrivacyOperations.RequestCommand("rectify-key", RECTIFICATION, INSTITUTION, "subject-1", SUBJECT_VERIFIED));
        operations.approve(rectify.requestId(), admin);
        operations.rectify(rectify.requestId(), Map.of("name", "Corrected Synthetic Person"), Set.of("name"), admin);
        assert operations.auditEntries().stream().filter(entry -> entry.action().equals("rectification"))
                .allMatch(entry -> entry.safeDetails().keySet().stream().noneMatch(key -> key.equals("old") || key.equals("new")));

        operations.grantConsent("subject-1", "optional-communications", INSTITUTION);
        assert operations.optionalProcessingAllowed("subject-1");
        var restriction = operations.submit(new PrivacyOperations.RequestCommand("restriction-key", RESTRICTION, INSTITUTION, "subject-1", SUBJECT_VERIFIED));
        operations.approve(restriction.requestId(), admin);
        operations.restrict(restriction.requestId(), admin);
        assert !operations.optionalProcessingAllowed("subject-1");

        var withdrawal = operations.submit(new PrivacyOperations.RequestCommand("withdraw-key", CONSENT_WITHDRAWAL, INSTITUTION, "subject-1", SUBJECT_VERIFIED));
        operations.approve(withdrawal.requestId(), admin);
        operations.withdrawConsent(withdrawal.requestId(), admin);
        assert !operations.optionalProcessingAllowed("subject-1");

        var erasure = operations.submit(new PrivacyOperations.RequestCommand("erase-key", ERASURE, INSTITUTION, "subject-1", SUBJECT_VERIFIED));
        operations.approve(erasure.requestId(), admin);
        operations.applyHold("subject-1", INSTITUTION, admin, "hold-key");
        assert operations.erase(erasure.requestId(), admin).status() == BLOCKED;
        operations.releaseHold("subject-1", INSTITUTION, admin);
        assert operations.erase(erasure.requestId(), admin).status() == COMPLETED;
        assert operations.tombstones().size() == 2;
        assert admission != null;

        var transfer = new PrivacyOperations.Transfer(UUID.randomUUID(), IN, EU, "support", "contract", List.of("encryption", "approved-subprocessor"), NOW.plusSeconds(60), "");
        expectFailure(() -> operations.approveTransfer(transfer, new PrivacyOperations.Admin("admin", true, true, "")));
        var approvedTransfer = operations.approveTransfer(transfer, admin);
        assert operations.canTransfer(approvedTransfer.transferId(), IN, EU);
        System.out.println("privacy self-check passed");
    }

    private static void expectFailure(Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected privacy operation to fail");
        } catch (PrivacyOperations.PrivacyException | IllegalArgumentException expected) {
            // fail closed is the contract
        }
    }
}
