package com.subhrodip.placementportal.audit.privacy

import com.subhrodip.placementportal.audit.privacy.PrivacyOperations.ExportFormat.JSON
import com.subhrodip.placementportal.audit.privacy.PrivacyOperations.Region.EU
import com.subhrodip.placementportal.audit.privacy.PrivacyOperations.Region.IN
import com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestStatus.BLOCKED
import com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestStatus.COMPLETED
import com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestStatus.REJECTED
import com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestType.ACCESS
import com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestType.CONSENT_WITHDRAWAL
import com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestType.ERASURE
import com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestType.RECTIFICATION
import com.subhrodip.placementportal.audit.privacy.PrivacyOperations.RequestType.RESTRICTION
import com.subhrodip.placementportal.audit.privacy.PrivacyOperations.Verification.SUBJECT_VERIFIED
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** Executable contract check; it intentionally uses synthetic data only. */
object PrivacyOperationsSelfTest {
    private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val NOW = Instant.parse("2026-01-01T00:00:00Z")

    @JvmStatic
    fun main(args: Array<String>) {
        val operations = PrivacyOperations(Clock.fixed(NOW, ZoneOffset.UTC))
        operations.registerPolicy(
            PrivacyOperations.Policy("operational", "admissions", "contract", "notice-1", "operational-short", false, false),
        )
        operations.registerPolicy(
            PrivacyOperations.Policy("academic", "transcript", "legal-obligation", "notice-1", "academic-record", false, true),
        )

        val admission = operations.registerPersonalData(
            "admissions-student-service",
            INSTITUTION,
            "subject-1",
            "operational",
            emptySet(),
            mapOf("name" to "Synthetic Person"),
        )
        operations.registerPersonalData(
            "assessment-result-service",
            INSTITUTION,
            "subject-1",
            "academic",
            setOf("grade"),
            mapOf("grade" to "A", "comment" to "private"),
        )
        expectFailure {
            operations.registerPersonalData("finance-service", INSTITUTION, "subject-1", "missing", emptySet(), emptyMap())
        }

        val access = operations.submit(PrivacyOperations.RequestCommand("access-key", ACCESS, INSTITUTION, "subject-1", SUBJECT_VERIFIED))
        assert(
            operations.submit(PrivacyOperations.RequestCommand("access-key", ACCESS, INSTITUTION, "subject-1", SUBJECT_VERIFIED))
                .requestId == access.requestId,
        )
        expectFailure {
            operations.submit(
                PrivacyOperations.RequestCommand("cross-key", ACCESS, UUID.randomUUID(), "subject-1", SUBJECT_VERIFIED),
            )
        }
        val rejected = operations.submit(PrivacyOperations.RequestCommand("reject-key", ACCESS, INSTITUTION, "subject-1", SUBJECT_VERIFIED))
        assert(operations.reject(rejected.requestId, PrivacyOperations.Admin("admin", true, true, "not required")).status == REJECTED)
        expectFailure { operations.approve(access.requestId, PrivacyOperations.Admin("admin", true, false, "reason")) }
        val admin = PrivacyOperations.Admin("admin", true, true, "privacy request review")
        operations.approve(access.requestId, admin)
        val artifact = operations.createExport(access.requestId, JSON, admin, "export-key")
        assert(artifact.institutionId == INSTITUTION)
        assert(artifact.downloadCapability.length >= 32)
        assert(operations.download(artifact, artifact.downloadCapability).contains("Synthetic Person"))

        val rectify = operations.submit(
            PrivacyOperations.RequestCommand("rectify-key", RECTIFICATION, INSTITUTION, "subject-1", SUBJECT_VERIFIED),
        )
        operations.approve(rectify.requestId, admin)
        operations.rectify(rectify.requestId, mapOf("name" to "Corrected Synthetic Person"), setOf("name"), admin)
        assert(
            operations.auditEntries().filter { it.action == "rectification" }
                .all { entry -> entry.safeDetails.keys.none { it == "old" || it == "new" } },
        )

        operations.grantConsent("subject-1", "optional-communications", INSTITUTION)
        assert(operations.optionalProcessingAllowed("subject-1"))
        val restriction = operations.submit(
            PrivacyOperations.RequestCommand("restriction-key", RESTRICTION, INSTITUTION, "subject-1", SUBJECT_VERIFIED),
        )
        operations.approve(restriction.requestId, admin)
        operations.restrict(restriction.requestId, admin)
        assert(!operations.optionalProcessingAllowed("subject-1"))

        val withdrawal = operations.submit(
            PrivacyOperations.RequestCommand("withdraw-key", CONSENT_WITHDRAWAL, INSTITUTION, "subject-1", SUBJECT_VERIFIED),
        )
        operations.approve(withdrawal.requestId, admin)
        operations.withdrawConsent(withdrawal.requestId, admin)
        assert(!operations.optionalProcessingAllowed("subject-1"))

        val erasure = operations.submit(
            PrivacyOperations.RequestCommand("erase-key", ERASURE, INSTITUTION, "subject-1", SUBJECT_VERIFIED),
        )
        operations.approve(erasure.requestId, admin)
        operations.applyHold("subject-1", INSTITUTION, admin, "hold-key")
        assert(operations.erase(erasure.requestId, admin).status == BLOCKED)
        operations.releaseHold("subject-1", INSTITUTION, admin)
        assert(operations.erase(erasure.requestId, admin).status == COMPLETED)
        assert(operations.tombstones().size == 2)
        assert(admission != null)

        val transfer = PrivacyOperations.Transfer(
            UUID.randomUUID(),
            IN,
            EU,
            "support",
            "contract",
            listOf("encryption", "approved-subprocessor"),
            NOW.plusSeconds(60),
            "",
        )
        expectFailure { operations.approveTransfer(transfer, PrivacyOperations.Admin("admin", true, true, "")) }
        val approvedTransfer = operations.approveTransfer(transfer, admin)
        assert(operations.canTransfer(approvedTransfer.transferId, IN, EU))
        assert(!operations.optionalProcessingAllowed("unknown-subject"))
        println("privacy self-check passed")
    }

    internal fun expectFailure(action: Runnable) {
        try {
            action.run()
            throw AssertionError("expected privacy operation to fail")
        } catch (_: PrivacyOperations.PrivacyException) {
            // fail closed is the contract
        } catch (_: IllegalArgumentException) {
            // fail closed is the contract
        }
    }
}
