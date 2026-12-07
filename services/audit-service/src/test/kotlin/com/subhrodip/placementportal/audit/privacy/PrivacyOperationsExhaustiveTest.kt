package com.subhrodip.placementportal.audit.privacy

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class PrivacyOperationsExhaustiveTest {
    @Test
    fun validatesPoliciesScopesAndRequests() {
        assertThrows(IllegalArgumentException::class.java) { PrivacyOperations.Policy("", "p", "l", "n", "r", false, false) }
        assertThrows(IllegalArgumentException::class.java) { PrivacyOperations.Policy("i", "", "l", "n", "r", false, false) }
        assertThrows(IllegalArgumentException::class.java) { PrivacyOperations.Policy("i", "p", "", "n", "r", false, false) }
        assertThrows(IllegalArgumentException::class.java) { PrivacyOperations.Policy("i", "p", "l", "", "r", false, false) }
        assertThrows(IllegalArgumentException::class.java) { PrivacyOperations.Policy("i", "p", "l", "n", "", false, false) }
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            fixture().registerPersonalData("owner", INSTITUTION, "subject", "missing", emptySet(), emptyMap())
        }
        val operations = fixture()
        assertThrows(IllegalArgumentException::class.java) {
            operations.registerPersonalData(null, INSTITUTION, "subject", "default", emptySet(), emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            operations.registerPersonalData("owner", null, "subject", "default", emptySet(), emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            operations.registerPersonalData("owner", INSTITUTION, "", "default", emptySet(), emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            operations.registerPersonalData(" ", INSTITUTION, "subject-null", "default", emptySet(), emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            operations.registerPersonalData("owner", INSTITUTION, null, "default", emptySet(), emptyMap())
        }
        operations.registerPersonalData("owner", INSTITUTION, "subject", "default", emptySet(), emptyMap())
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.registerPersonalData("owner2", UUID.randomUUID(), "subject", "default", emptySet(), emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) { operations.submit(null) }
        assertThrows(IllegalArgumentException::class.java) {
            operations.submit(
                PrivacyOperations.RequestCommand(
                    " ",
                    PrivacyOperations.RequestType.ACCESS,
                    INSTITUTION,
                    "subject",
                    PrivacyOperations.Verification.SUBJECT_VERIFIED,
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            operations.submit(
                PrivacyOperations.RequestCommand(
                    null,
                    PrivacyOperations.RequestType.ACCESS,
                    INSTITUTION,
                    "subject",
                    PrivacyOperations.Verification.SUBJECT_VERIFIED,
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            operations.submit(
                PrivacyOperations.RequestCommand(
                    "key",
                    null,
                    INSTITUTION,
                    "subject",
                    PrivacyOperations.Verification.SUBJECT_VERIFIED,
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            operations.submit(
                PrivacyOperations.RequestCommand(
                    "key",
                    PrivacyOperations.RequestType.ACCESS,
                    null,
                    "subject",
                    PrivacyOperations.Verification.SUBJECT_VERIFIED,
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            operations.submit(
                PrivacyOperations.RequestCommand(
                    "key",
                    PrivacyOperations.RequestType.ACCESS,
                    INSTITUTION,
                    "",
                    PrivacyOperations.Verification.SUBJECT_VERIFIED,
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            operations.submit(
                PrivacyOperations.RequestCommand(
                    "key-null-subject",
                    PrivacyOperations.RequestType.ACCESS,
                    INSTITUTION,
                    null,
                    PrivacyOperations.Verification.SUBJECT_VERIFIED,
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            operations.submit(
                PrivacyOperations.RequestCommand("key", PrivacyOperations.RequestType.ACCESS, INSTITUTION, "subject", null),
            )
        }
        val first = operations.submit(command("key", PrivacyOperations.RequestType.ACCESS, "subject"))
        assertEquals(first.requestId, operations.submit(command("key", PrivacyOperations.RequestType.ACCESS, "subject")).requestId)
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.submit(
                PrivacyOperations.RequestCommand(
                    "other-key",
                    PrivacyOperations.RequestType.ACCESS,
                    UUID.randomUUID(),
                    "subject",
                    PrivacyOperations.Verification.SUBJECT_VERIFIED,
                ),
            )
        }
    }

    @Test
    fun coversApprovalRejectionAndExports() {
        val operations = fixture()
        val admin = PrivacyOperations.Admin("admin", true, true, "review")
        val noRole = PrivacyOperations.Admin("admin", false, true, "review")
        val noMfa = PrivacyOperations.Admin("admin", true, false, "review")
        val noReason = PrivacyOperations.Admin("admin", true, true, " ")
        val nullReason = PrivacyOperations.Admin("admin", true, true, null)
        assertThrows(PrivacyOperations.PrivacyException::class.java) { noRole.requireApprovalAuthority() }
        assertThrows(PrivacyOperations.PrivacyException::class.java) { noMfa.requireApprovalAuthority() }
        assertThrows(PrivacyOperations.PrivacyException::class.java) { noReason.requireApprovalAuthority() }
        assertThrows(PrivacyOperations.PrivacyException::class.java) { nullReason.requireApprovalAuthority() }
        assertThrows(PrivacyOperations.PrivacyException::class.java) { operations.approve(UUID.randomUUID(), admin) }
        val access = operations.submit(command("access", PrivacyOperations.RequestType.ACCESS, "subject"))
        assertEquals(PrivacyOperations.RequestStatus.APPROVED, operations.approve(access.requestId, admin).status)
        assertEquals(PrivacyOperations.RequestStatus.APPROVED, operations.approve(access.requestId, admin).status)
        operations.registerPersonalData("owner", INSTITUTION, "subject", "default", setOf("field"), mapOf("field" to "value"))
        val artifact = operations.createExport(access.requestId, PrivacyOperations.ExportFormat.JSON, admin, "export")
        assertEquals(
            artifact.artifactId,
            operations.createExport(access.requestId, PrivacyOperations.ExportFormat.JSON, admin, "export").artifactId,
        )
        assertTrue(operations.download(artifact, artifact.downloadCapability).contains("owner"))
        assertThrows(PrivacyOperations.PrivacyException::class.java) { operations.download(null, "x") }
        assertThrows(PrivacyOperations.PrivacyException::class.java) { operations.download(artifact, "x") }
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            PrivacyOperations(CLOCK).download(artifact, artifact.downloadCapability)
        }
        val expiredOperations = fixture()
        val expiredRequest = expiredOperations.submit(command("expired", PrivacyOperations.RequestType.ACCESS, "subject"))
        expiredOperations.approve(expiredRequest.requestId, admin)
        val expiredArtifact = expiredOperations.createExport(
            expiredRequest.requestId,
            PrivacyOperations.ExportFormat.JSON,
            admin,
            "expired-export",
        )
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            PrivacyOperations(Clock.offset(CLOCK, Duration.ofMinutes(16)))
                .download(expiredArtifact, expiredArtifact.downloadCapability)
        }
        val rejected = operations.submit(command("reject", PrivacyOperations.RequestType.ACCESS, "other"))
        assertEquals(PrivacyOperations.RequestStatus.REJECTED, operations.reject(rejected.requestId, admin).status)
        assertEquals(PrivacyOperations.RequestStatus.REJECTED, operations.reject(rejected.requestId, admin).status)
        val restricted = operations.submit(command("restricted", PrivacyOperations.RequestType.RESTRICTION, "subject"))
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.createExport(restricted.requestId, PrivacyOperations.ExportFormat.CSV, admin, "restricted-export")
        }
        val portability = operations.submit(command("portability", PrivacyOperations.RequestType.PORTABILITY, "subject"))
        operations.approve(portability.requestId, admin)
        val csv = operations.createExport(portability.requestId, PrivacyOperations.ExportFormat.CSV, admin, "csv")
        assertTrue(operations.download(csv, csv.downloadCapability).startsWith("owner,field,value"))
    }

    @Test
    fun coversRectificationRestrictionConsentAndErasure() {
        val operations = fixture()
        val admin = PrivacyOperations.Admin("admin", true, true, "review")
        operations.registerPersonalData(
            "owner",
            INSTITUTION,
            "subject",
            "default",
            setOf("kept"),
            mapOf("kept" to "value", "removed" to "secret"),
        )
        val rectification = operations.submit(command("rectify", PrivacyOperations.RequestType.RECTIFICATION, "subject"))
        operations.approve(rectification.requestId, admin)
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.rectify(rectification.requestId, emptyMap(), setOf("kept"), admin)
        }
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.rectify(rectification.requestId, mapOf("secret" to "x"), setOf("kept"), admin)
        }
        operations.rectify(rectification.requestId, mapOf("kept" to "new"), setOf("kept"), admin)
        val wrongRectification = operations.submit(command("wrong-rectify", PrivacyOperations.RequestType.ACCESS, "subject"))
        operations.approve(wrongRectification.requestId, admin)
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.rectify(wrongRectification.requestId, mapOf("kept" to "x"), setOf("kept"), admin)
        }
        val objection = operations.submit(command("objection", PrivacyOperations.RequestType.OBJECTION, "subject"))
        operations.approve(objection.requestId, admin)
        operations.restrict(objection.requestId, admin)
        val wrongRestriction = operations.submit(command("wrong-restrict", PrivacyOperations.RequestType.ACCESS, "subject"))
        operations.approve(wrongRestriction.requestId, admin)
        assertThrows(PrivacyOperations.PrivacyException::class.java) { operations.restrict(wrongRestriction.requestId, admin) }
        assertFalse(operations.optionalProcessingAllowed("subject"))
        assertFalse(operations.optionalProcessingAllowed("unknown"))
        val consent = operations.submit(command("consent", PrivacyOperations.RequestType.CONSENT_WITHDRAWAL, "subject"))
        operations.approve(consent.requestId, admin)
        assertThrows(PrivacyOperations.PrivacyException::class.java) { operations.withdrawConsent(objection.requestId, admin) }
        operations.grantConsent("subject", "analytics", INSTITUTION)
        operations.withdrawConsent(consent.requestId, admin)
        assertFalse(operations.optionalProcessingAllowed("subject"))
        assertThrows(PrivacyOperations.PrivacyException::class.java) { operations.grantConsent("subject", "", INSTITUTION) }
        assertThrows(PrivacyOperations.PrivacyException::class.java) { operations.grantConsent(null, "p", INSTITUTION) }
        assertThrows(PrivacyOperations.PrivacyException::class.java) { operations.grantConsent("subject", null, INSTITUTION) }
        assertThrows(PrivacyOperations.PrivacyException::class.java) { operations.grantConsent("unknown", "p", INSTITUTION) }

        val erasure = operations.submit(command("erase", PrivacyOperations.RequestType.ERASURE, "subject"))
        operations.approve(erasure.requestId, admin)
        val outcome = operations.erase(erasure.requestId, admin)
        assertEquals(PrivacyOperations.RequestStatus.COMPLETED, outcome.status)
        assertNotNull(outcome.tombstoneIds)
        val blocked = operations.submit(command("erase-blocked", PrivacyOperations.RequestType.ERASURE, "subject"))
        operations.approve(blocked.requestId, admin)
        operations.applyHold("subject", INSTITUTION, admin, "hold")
        assertEquals(PrivacyOperations.RequestStatus.BLOCKED, operations.erase(blocked.requestId, admin).status)
        operations.releaseHold("subject", INSTITUTION, admin)
        val sameHold = operations.applyHold("subject", INSTITUTION, admin, "hold-2")
        assertEquals(sameHold, operations.applyHold("subject", INSTITUTION, admin, "hold-3"))
        operations.releaseHold("unknown", INSTITUTION, admin)
        val wrongErasure = operations.submit(command("wrong-erase", PrivacyOperations.RequestType.ACCESS, "subject"))
        operations.approve(wrongErasure.requestId, admin)
        assertThrows(PrivacyOperations.PrivacyException::class.java) { operations.erase(wrongErasure.requestId, admin) }
    }

    @Test
    fun coversTransferBreachAndTimeBranches() {
        val operations = fixture()
        val admin = PrivacyOperations.Admin("admin", true, true, "review")
        val transferId = UUID.randomUUID()
        val valid = PrivacyOperations.Transfer(
            transferId,
            PrivacyOperations.Region.IN,
            PrivacyOperations.Region.EU,
            "purpose",
            "basis",
            listOf("scc"),
            Instant.parse("2026-01-02T00:00:00Z"),
            null,
        )
        assertThrows(PrivacyOperations.PrivacyException::class.java) { operations.approveTransfer(null, admin) }
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.approveTransfer(
                PrivacyOperations.Transfer(
                    transferId,
                    PrivacyOperations.Region.IN,
                    PrivacyOperations.Region.IN,
                    "p",
                    "b",
                    listOf("s"),
                    valid.expiresAt,
                    null,
                ),
                admin,
            )
        }
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.approveTransfer(
                PrivacyOperations.Transfer(
                    transferId,
                    PrivacyOperations.Region.IN,
                    PrivacyOperations.Region.EU,
                    "",
                    "b",
                    listOf("s"),
                    valid.expiresAt,
                    null,
                ),
                admin,
            )
        }
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.approveTransfer(
                PrivacyOperations.Transfer(
                    transferId,
                    PrivacyOperations.Region.IN,
                    PrivacyOperations.Region.EU,
                    "p",
                    "",
                    listOf("s"),
                    valid.expiresAt,
                    null,
                ),
                admin,
            )
        }
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.approveTransfer(
                PrivacyOperations.Transfer(
                    transferId,
                    PrivacyOperations.Region.IN,
                    PrivacyOperations.Region.EU,
                    "p",
                    "b",
                    emptyList(),
                    valid.expiresAt,
                    null,
                ),
                admin,
            )
        }
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.approveTransfer(
                PrivacyOperations.Transfer(
                    transferId,
                    PrivacyOperations.Region.IN,
                    PrivacyOperations.Region.EU,
                    "p",
                    "b",
                    listOf("s"),
                    Instant.parse("2025-01-01T00:00:00Z"),
                    null,
                ),
                admin,
            )
        }
        val approved = operations.approveTransfer(valid, admin)
        assertEquals("admin", approved.approvedBy)
        assertTrue(operations.canTransfer(transferId, PrivacyOperations.Region.IN, PrivacyOperations.Region.EU))
        assertFalse(operations.canTransfer(transferId, PrivacyOperations.Region.EU, PrivacyOperations.Region.IN))
        assertFalse(operations.canTransfer(transferId, PrivacyOperations.Region.IN, PrivacyOperations.Region.IN))
        assertFalse(operations.canTransfer(UUID.randomUUID(), PrivacyOperations.Region.IN, PrivacyOperations.Region.EU))
        val expiresNow = PrivacyOperations.Transfer(
            UUID.randomUUID(),
            PrivacyOperations.Region.IN,
            PrivacyOperations.Region.EU,
            "p",
            "b",
            listOf("s"),
            CLOCK.instant(),
            null,
        )
        operations.approveTransfer(expiresNow, admin)
        assertFalse(operations.canTransfer(expiresNow.transferId, expiresNow.from, expiresNow.to))
        assertThrows(PrivacyOperations.PrivacyException::class.java) { operations.registerBreach(null, admin) }
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.registerBreach(
                PrivacyOperations.Breach(UUID.randomUUID(), CLOCK.instant(), "high", "", CLOCK.instant(), "notify", "admin", listOf("e")),
                admin,
            )
        }
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.registerBreach(
                PrivacyOperations.Breach(UUID.randomUUID(), CLOCK.instant(), "high", "scope", CLOCK.instant(), "notify", "admin", emptyList()),
                admin,
            )
        }
        assertNotNull(
            operations.registerBreach(
                PrivacyOperations.Breach(UUID.randomUUID(), CLOCK.instant(), "high", "scope", CLOCK.instant(), "notify", "admin", listOf("e")),
                admin,
            ),
        )
        assertTrue(operations.auditEntries().isNotEmpty())
    }

    @Test
    fun coversSelfCheckAssertionFailurePath() {
        assertThrows(AssertionError::class.java) { PrivacyOperationsSelfTest.expectFailure {} }
        PrivacyOperationsSelfTest.main(emptyArray())
    }

    @Test
    fun rejectsWrongExportAndConsentTypesAndFiltersSubjectRecords() {
        val operations = fixture()
        PrivacyOperations()
        val admin = PrivacyOperations.Admin("admin", true, true, "review")
        operations.registerPersonalData("finance", INSTITUTION, "subject", "default", emptySet(), emptyMap())
        operations.registerPersonalData("finance", INSTITUTION, "other", "default", emptySet(), emptyMap())
        val wrong = operations.submit(command("wrong-export", PrivacyOperations.RequestType.ERASURE, "subject"))
        operations.approve(wrong.requestId, admin)
        assertThrows(PrivacyOperations.PrivacyException::class.java) {
            operations.createExport(wrong.requestId, PrivacyOperations.ExportFormat.JSON, admin, "export-key")
        }
        assertThrows(PrivacyOperations.PrivacyException::class.java) { operations.withdrawConsent(wrong.requestId, admin) }
        val records = PrivacyOperations::class.java.getDeclaredMethod("recordsFor", String::class.java, UUID::class.java)
        records.isAccessible = true
        assertEquals(emptyList<Any>(), records.invoke(operations, "subject", null))
        assertEquals(emptyList<Any>(), records.invoke(operations, "subject", UUID.randomUUID()))
        assertEquals(1, (records.invoke(operations, "subject", INSTITUTION) as List<*>).size)
    }

    private companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001")
        private val CLOCK = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)

        private fun fixture(): PrivacyOperations {
            val operations = PrivacyOperations(CLOCK)
            operations.registerPolicy(PrivacyOperations.Policy("default", "privacy", "legal", "v1", "short", false, false))
            return operations
        }

        private fun command(key: String, type: PrivacyOperations.RequestType, subject: String): PrivacyOperations.RequestCommand =
            PrivacyOperations.RequestCommand(key, type, INSTITUTION, subject, PrivacyOperations.Verification.SUBJECT_VERIFIED)
    }
}
