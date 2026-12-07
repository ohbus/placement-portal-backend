package com.subhrodip.placementportal.audit.privacy

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Locale
import java.util.UUID

/** Small, dependency-free privacy authority used by the audit service and its contract tests. */
class PrivacyOperations(private val clock: Clock = Clock.systemUTC()) {
    enum class RequestType { ACCESS, RECTIFICATION, ERASURE, RESTRICTION, PORTABILITY, OBJECTION, CONSENT_WITHDRAWAL }
    enum class RequestStatus { PENDING_APPROVAL, APPROVED, IN_PROGRESS, COMPLETED, BLOCKED, REJECTED }
    enum class Verification { SUBJECT_VERIFIED, ADMIN_VERIFIED }
    enum class Region { IN, EU }
    enum class ExportFormat { JSON, CSV }

    data class Policy(
        val id: String,
        val purpose: String,
        val legalBasis: String,
        val noticeVersion: String,
        val retentionClass: String,
        val consentRequired: Boolean,
        val mandatoryRetention: Boolean,
    ) {
        init {
            require(
                id.isNotBlank() && purpose.isNotBlank() && legalBasis.isNotBlank() &&
                    noticeVersion.isNotBlank() && retentionClass.isNotBlank(),
            ) { "privacy policy is incomplete" }
        }
    }

    data class RequestCommand(
        val idempotencyKey: String?,
        val type: RequestType?,
        val institutionId: UUID?,
        val subjectRef: String?,
        val verification: Verification?,
    )

    data class RequestView(
        val requestId: UUID,
        val type: RequestType,
        val institutionId: UUID,
        val subjectRef: String,
        val status: RequestStatus,
        val createdAt: Instant,
    )

    data class Admin(
        val actorId: String,
        val platformSuperAdmin: Boolean,
        val mfaRecent: Boolean,
        val reason: String?,
    ) {
        fun requireApprovalAuthority() {
            if (!platformSuperAdmin || !mfaRecent || reason.isNullOrBlank()) {
                throw PrivacyException("platform super-admin MFA and reason are required")
            }
        }
    }

    data class ExportArtifact(
        val artifactId: UUID,
        val requestId: UUID,
        val format: ExportFormat,
        val expiresAt: Instant,
        val downloadCapability: String,
        val institutionId: UUID,
    )

    data class ErasureOutcome(
        val status: RequestStatus,
        val deletedOwners: List<String>,
        val anonymizedOwners: List<String>,
        val blockedOwners: List<String>,
        val tombstoneIds: List<UUID>,
    )

    data class Transfer(
        val transferId: UUID,
        val from: Region,
        val to: Region,
        val purpose: String,
        val legalBasis: String,
        val safeguards: List<String>,
        val expiresAt: Instant,
        val approvedBy: String?,
    )

    data class Breach(
        val breachId: UUID,
        val discoveredAt: Instant,
        val risk: String,
        val affectedScope: String,
        val notificationDeadline: Instant,
        val notificationDecision: String,
        val approvedBy: String?,
        val evidenceRefs: List<String>,
    )

    data class AuditEntry(
        val eventId: UUID,
        val action: String,
        val institutionId: UUID?,
        val subjectRef: String?,
        val actorId: String,
        val outcome: String,
        val safeDetails: Map<String, String>,
        val occurredAt: Instant,
    )

    private class MutableRequest(
        val command: RequestCommand,
        val createdAt: Instant,
    ) {
        val id: UUID = UUID.randomUUID()
        var status: RequestStatus = RequestStatus.PENDING_APPROVAL

        fun view(): RequestView = RequestView(
            id,
            command.type!!,
            command.institutionId!!,
            command.subjectRef!!,
            status,
            createdAt,
        )
    }

    private class PersonalData(
        val owner: String,
        val institutionId: UUID,
        val subjectRef: String,
        val policy: Policy,
        retainedFields: Set<String>,
        fields: Map<String, String>,
    ) {
        val id: UUID = UUID.randomUUID()
        val retainedFields: Set<String> = retainedFields.toSet()
        val fields: MutableMap<String, String> = LinkedHashMap(fields)
        var restricted: Boolean = false
    }

    private val policies = mutableMapOf<String, Policy>()
    private val requests = linkedMapOf<UUID, MutableRequest>()
    private val requestKeys = mutableMapOf<String, UUID>()
    private val data = linkedMapOf<UUID, PersonalData>()
    private val subjectInstitutions = mutableMapOf<String, UUID>()
    private val artifacts = mutableMapOf<UUID, ExportArtifact>()
    private val artifactKeys = mutableMapOf<String, UUID>()
    private val activeConsents = mutableMapOf<Pair<UUID, String>, String>()
    private val holds = mutableMapOf<Pair<UUID, String>, UUID>()
    private val transfers = mutableMapOf<UUID, Transfer>()
    private val tombstones = mutableListOf<UUID>()
    private val audit = mutableListOf<AuditEntry>()

    fun registerPolicy(policy: Policy) {
        policies[policy.id] = policy
    }

    fun registerPersonalData(
        owner: String?,
        institutionId: UUID?,
        subjectRef: String?,
        policyId: String,
        retainedFields: Set<String>,
        fields: Map<String, String>,
    ): UUID {
        val policy = requiredPolicy(policyId)
        if (owner.isNullOrBlank() || institutionId == null || subjectRef.isNullOrBlank()) {
            throw IllegalArgumentException("personal data scope is incomplete")
        }
        val previous = subjectInstitutions.putIfAbsent(subjectRef, institutionId)
        if (previous != null && previous != institutionId) {
            throw PrivacyException("subject is outside institution scope")
        }
        val personalData = PersonalData(owner, institutionId, subjectRef, policy, retainedFields, fields)
        data[personalData.id] = personalData
        return personalData.id
    }

    fun submit(command: RequestCommand?): RequestView {
        if (command == null || command.idempotencyKey.isNullOrBlank() ||
            command.type == null || command.institutionId == null || command.subjectRef.isNullOrBlank() ||
            command.verification == null
        ) {
            throw IllegalArgumentException("privacy request is incomplete")
        }
        val existing = requestKeys[command.idempotencyKey]
        if (existing != null) {
            return requests.getValue(existing).view()
        }
        val knownInstitution = subjectInstitutions[command.subjectRef]
        if (knownInstitution != null && knownInstitution != command.institutionId) {
            throw PrivacyException("privacy request denied")
        }
        val request = MutableRequest(command, now())
        requests[request.id] = request
        requestKeys[command.idempotencyKey] = request.id
        record(
            "privacy-request",
            command.institutionId,
            command.subjectRef,
            "self-service",
            "accepted",
            mapOf("requestType" to command.type.name, "verification" to command.verification.name),
        )
        return request.view()
    }

    fun approve(requestId: UUID, admin: Admin): RequestView {
        admin.requireApprovalAuthority()
        val request = requiredRequest(requestId)
        if (request.status == RequestStatus.PENDING_APPROVAL) {
            request.status = RequestStatus.APPROVED
            record(
                "privacy-approval",
                request.command.institutionId,
                request.command.subjectRef,
                admin.actorId,
                "approved",
                mapOf("requestId" to request.id.toString()),
            )
        }
        return request.view()
    }

    fun reject(requestId: UUID, admin: Admin): RequestView {
        admin.requireApprovalAuthority()
        val request = requiredRequest(requestId)
        if (request.status == RequestStatus.PENDING_APPROVAL) {
            request.status = RequestStatus.REJECTED
            record(
                "privacy-rejection",
                request.command.institutionId,
                request.command.subjectRef,
                admin.actorId,
                "rejected",
                mapOf("requestId" to request.id.toString()),
            )
        }
        return request.view()
    }

    fun createExport(requestId: UUID, format: ExportFormat, admin: Admin, idempotencyKey: String): ExportArtifact {
        admin.requireApprovalAuthority()
        var request = requiredRequest(requestId)
        val key = "$requestId:$idempotencyKey"
        val existing = artifactKeys[key]
        if (existing != null) return artifacts.getValue(existing)
        request = approvedRequest(requestId)
        if (request.command.type != RequestType.ACCESS && request.command.type != RequestType.PORTABILITY) {
            throw PrivacyException("request does not produce an export")
        }
        val expiresAt = now().plus(Duration.ofMinutes(15))
        val downloadCapability = UUID.randomUUID().toString() + UUID.randomUUID().toString()
        val artifact = ExportArtifact(
            UUID.randomUUID(),
            requestId,
            format,
            expiresAt,
            downloadCapability,
            request.command.institutionId!!,
        )
        artifacts[artifact.artifactId] = artifact
        artifactKeys[key] = artifact.artifactId
        record(
            "export",
            request.command.institutionId,
            request.command.subjectRef,
            admin.actorId,
            "created",
            mapOf(
                "artifactId" to artifact.artifactId.toString(),
                "format" to format.name,
                "expiresAt" to expiresAt.toString(),
            ),
        )
        request.status = RequestStatus.COMPLETED
        return artifact
    }

    fun download(artifact: ExportArtifact?, downloadCapability: String?): String {
        if (artifact == null || artifact.downloadCapability != downloadCapability || now().isAfter(artifact.expiresAt)) {
            throw PrivacyException("download capability is invalid or expired")
        }
        val request = requiredRequest(artifact.requestId)
        val records = recordsFor(request.command.subjectRef!!, request.command.institutionId)
        record(
            "export-download",
            request.command.institutionId,
            request.command.subjectRef,
            "subject",
            "completed",
            mapOf("artifactId" to artifact.artifactId.toString()),
        )
        return if (artifact.format == ExportFormat.JSON) json(records) else csv(records)
    }

    fun rectify(requestId: UUID, changes: Map<String, String>, permittedFields: Set<String>, admin: Admin) {
        admin.requireApprovalAuthority()
        val request = approvedRequest(requestId)
        if (request.command.type != RequestType.RECTIFICATION || changes.isEmpty() || !permittedFields.containsAll(changes.keys)) {
            throw PrivacyException("rectification contains a prohibited field")
        }
        for (record in recordsFor(request.command.subjectRef!!, request.command.institutionId)) {
            changes.forEach { (field, value) -> record.fields[field] = value }
            val details = linkedMapOf<String, String>("fields" to changes.keys.joinToString(","))
            changes.forEach { (field, value) -> details["${field}Hash"] = hash(value) }
            record(
                "rectification",
                request.command.institutionId,
                request.command.subjectRef,
                admin.actorId,
                "completed",
                details,
            )
        }
        request.status = RequestStatus.COMPLETED
    }

    fun restrict(requestId: UUID, admin: Admin) {
        admin.requireApprovalAuthority()
        val request = approvedRequest(requestId)
        if (request.command.type != RequestType.RESTRICTION && request.command.type != RequestType.OBJECTION) {
            throw PrivacyException("request is not a restriction or objection")
        }
        recordsFor(request.command.subjectRef!!, request.command.institutionId).forEach { it.restricted = true }
        request.status = RequestStatus.COMPLETED
        record(
            request.command.type.name.lowercase(Locale.ROOT),
            request.command.institutionId,
            request.command.subjectRef,
            admin.actorId,
            "completed",
            emptyMap(),
        )
    }

    fun withdrawConsent(requestId: UUID, admin: Admin) {
        admin.requireApprovalAuthority()
        val request = approvedRequest(requestId)
        if (request.command.type != RequestType.CONSENT_WITHDRAWAL) {
            throw PrivacyException("request is not consent withdrawal")
        }
        activeConsents.remove(request.command.institutionId!! to request.command.subjectRef!!)
        request.status = RequestStatus.COMPLETED
        record(
            "consent-withdrawal",
            request.command.institutionId,
            request.command.subjectRef,
            admin.actorId,
            "completed",
            emptyMap(),
        )
    }

    fun grantConsent(subjectRef: String?, purpose: String?, institutionId: UUID) {
        if (subjectRef == null || purpose.isNullOrBlank() || institutionId != subjectInstitutions[subjectRef]) {
            throw PrivacyException("consent subject is outside institution scope")
        }
        activeConsents[institutionId to subjectRef] = purpose
        record("consent", institutionId, subjectRef, "subject", "granted", mapOf("purpose" to purpose))
    }

    fun erase(requestId: UUID, admin: Admin): ErasureOutcome {
        admin.requireApprovalAuthority()
        val request = approvedRequest(requestId)
        if (request.command.type != RequestType.ERASURE) throw PrivacyException("request is not erasure")
        if (holds.containsKey(request.command.institutionId!! to request.command.subjectRef!!)) {
            request.status = RequestStatus.BLOCKED
            record(
                "erasure",
                request.command.institutionId,
                request.command.subjectRef,
                admin.actorId,
                "blocked-by-hold",
                emptyMap(),
            )
            return ErasureOutcome(RequestStatus.BLOCKED, emptyList(), emptyList(), listOf("audit-service"), emptyList())
        }
        val deleted = mutableListOf<String>()
        val anonymized = mutableListOf<String>()
        val subjectTombstones = mutableListOf<UUID>()
        for (record in recordsFor(request.command.subjectRef!!, request.command.institutionId).toList()) {
            record.retainedFields.forEach { field ->
                record.fields[field] = "ANONYMIZED-${hash(record.fields.getOrDefault(field, ""))}"
            }
            record.fields.keys.removeIf { field -> field !in record.retainedFields }
            val tombstone = UUID.randomUUID()
            tombstones.add(tombstone)
            subjectTombstones.add(tombstone)
            if (record.fields.isEmpty()) {
                data.remove(record.id)
                deleted.add(record.owner)
            } else {
                anonymized.add(record.owner)
            }
        }
        request.status = RequestStatus.COMPLETED
        record(
            "erasure",
            request.command.institutionId,
            request.command.subjectRef,
            admin.actorId,
            "completed",
            mapOf(
                "deletedOwners" to deleted.joinToString(","),
                "anonymizedOwners" to anonymized.joinToString(","),
            ),
        )
        return ErasureOutcome(
            RequestStatus.COMPLETED,
            deleted.toList(),
            anonymized.toList(),
            emptyList(),
            subjectTombstones.toList(),
        )
    }

    fun applyHold(subjectRef: String, institutionId: UUID, admin: Admin, idempotencyKey: String): UUID {
        admin.requireApprovalAuthority()
        val key = institutionId to subjectRef
        val existing = holds[key]
        if (existing != null) return existing
        val holdId = UUID.randomUUID()
        holds[key] = holdId
        record(
            "legal-hold",
            institutionId,
            subjectRef,
            admin.actorId,
            "applied",
            mapOf("holdId" to holdId.toString(), "idempotencyKey" to idempotencyKey),
        )
        return holdId
    }

    fun releaseHold(subjectRef: String, institutionId: UUID, admin: Admin) {
        admin.requireApprovalAuthority()
        val holdId = holds.remove(institutionId to subjectRef)
        if (holdId != null) {
            record(
                "legal-hold",
                institutionId,
                subjectRef,
                admin.actorId,
                "released",
                mapOf("holdId" to holdId.toString()),
            )
        }
    }

    fun approveTransfer(transfer: Transfer?, admin: Admin): Transfer {
        admin.requireApprovalAuthority()
        if (transfer == null || transfer.from == transfer.to || transfer.purpose.isBlank() ||
            transfer.legalBasis.isBlank() || transfer.safeguards.isEmpty() || transfer.expiresAt.isBefore(now())
        ) {
            throw PrivacyException("explicit transfer record is incomplete")
        }
        val approved = Transfer(
            transfer.transferId,
            transfer.from,
            transfer.to,
            transfer.purpose,
            transfer.legalBasis,
            transfer.safeguards.toList(),
            transfer.expiresAt,
            admin.actorId,
        )
        transfers[approved.transferId] = approved
        record(
            "transfer-approval",
            null,
            null,
            admin.actorId,
            "approved",
            mapOf("transferId" to approved.transferId.toString()),
        )
        return approved
    }

    fun canTransfer(transferId: UUID, from: Region, to: Region): Boolean {
        val transfer = transfers[transferId]
        return transfer != null && transfer.from == from && transfer.to == to && transfer.expiresAt.isAfter(now())
    }

    fun registerBreach(breach: Breach?, admin: Admin): Breach {
        admin.requireApprovalAuthority()
        if (breach == null || breach.affectedScope.isBlank() || breach.evidenceRefs.isEmpty()) {
            throw PrivacyException("breach evidence is incomplete")
        }
        record(
            "breach-register",
            null,
            null,
            admin.actorId,
            "recorded",
            mapOf("breachId" to breach.breachId.toString(), "risk" to breach.risk),
        )
        return breach
    }

    fun optionalProcessingAllowed(subjectRef: String): Boolean {
        val institutionId = subjectInstitutions[subjectRef] ?: return false
        return activeConsents.containsKey(institutionId to subjectRef) &&
            recordsFor(subjectRef, institutionId).none { it.restricted }
    }

    fun auditEntries(): List<AuditEntry> = audit.toList()

    fun tombstones(): List<UUID> = tombstones.toList()

    private fun requiredPolicy(id: String): Policy =
        policies[id] ?: throw PrivacyException("active privacy policy is required")

    private fun requiredRequest(id: UUID): MutableRequest =
        requests[id] ?: throw PrivacyException("privacy request is not visible")

    private fun approvedRequest(id: UUID): MutableRequest {
        val request = requiredRequest(id)
        if (request.status != RequestStatus.APPROVED &&
            request.status != RequestStatus.IN_PROGRESS &&
            request.status != RequestStatus.BLOCKED
        ) {
            throw PrivacyException("privacy request is not approved")
        }
        request.status = RequestStatus.IN_PROGRESS
        return request
    }

    private fun recordsFor(subjectRef: String, institutionId: UUID?): List<PersonalData> {
        if (institutionId == null) return emptyList()
        return data.values.filter { it.subjectRef == subjectRef && it.institutionId == institutionId }
    }

    private fun record(
        action: String,
        institutionId: UUID?,
        subjectRef: String?,
        actorId: String,
        outcome: String,
        safeDetails: Map<String, String>,
    ) {
        audit.add(
            AuditEntry(
                UUID.randomUUID(),
                action,
                institutionId,
                subjectRef,
                actorId,
                outcome,
                safeDetails.toMap(),
                now(),
            ),
        )
    }

    private fun json(records: List<PersonalData>): String {
        val result = StringBuilder("[")
        for (i in records.indices) {
            if (i > 0) result.append(',')
            val record = records[i]
            result.append("{\"owner\":\"").append(escape(record.owner)).append("\",\"fields\":{")
            var field = 0
            for ((key, value) in record.fields) {
                if (field++ > 0) result.append(',')
                result.append("\"").append(escape(key)).append("\":\"").append(escape(value)).append("\"")
            }
            result.append("}}")
        }
        return result.append(']').toString()
    }

    private fun csv(records: List<PersonalData>): String {
        val result = StringBuilder("owner,field,value\n")
        records.forEach { record ->
            record.fields.forEach { (field, value) ->
                result.append(record.owner).append(',').append(field).append(',').append(escape(value)).append('\n')
            }
        }
        return result.toString()
    }

    private fun now(): Instant = clock.instant()

    class PrivacyException(message: String) : RuntimeException(message) {
        companion object {
            private const val serialVersionUID = 1L
        }
    }

    private companion object {
        private fun escape(value: String): String =
            value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")

        private fun hash(value: String): String =
            try {
                Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8)),
                )
            } catch (impossible: NoSuchAlgorithmException) {
                throw AssertionError(impossible)
            }
    }
}
