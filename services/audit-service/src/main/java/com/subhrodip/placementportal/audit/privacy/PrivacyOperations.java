package com.subhrodip.placementportal.audit.privacy;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Small, dependency-free privacy authority used by the audit service and its contract tests. */
public final class PrivacyOperations {
    public enum RequestType { ACCESS, RECTIFICATION, ERASURE, RESTRICTION, PORTABILITY, OBJECTION, CONSENT_WITHDRAWAL }
    public enum RequestStatus { PENDING_APPROVAL, APPROVED, IN_PROGRESS, COMPLETED, BLOCKED, REJECTED }
    public enum Verification { SUBJECT_VERIFIED, ADMIN_VERIFIED }
    public enum Region { IN, EU }
    public enum ExportFormat { JSON, CSV }

    public record Policy(String id, String purpose, String legalBasis, String noticeVersion,
                         String retentionClass, boolean consentRequired, boolean mandatoryRetention) {
        public Policy {
            if (id == null || id.isBlank() || purpose == null || purpose.isBlank() || legalBasis == null || legalBasis.isBlank()
                    || noticeVersion == null || noticeVersion.isBlank() || retentionClass == null || retentionClass.isBlank()) {
                throw new IllegalArgumentException("privacy policy is incomplete");
            }
        }
    }

    public record RequestCommand(String idempotencyKey, RequestType type, UUID institutionId,
                                 String subjectRef, Verification verification) {}

    public record RequestView(UUID requestId, RequestType type, UUID institutionId,
                              String subjectRef, RequestStatus status, Instant createdAt) {}

    public record Admin(String actorId, boolean platformSuperAdmin, boolean mfaRecent, String reason) {
        public void requireApprovalAuthority() {
            if (!platformSuperAdmin || !mfaRecent || reason == null || reason.isBlank()) {
                throw new PrivacyException("platform super-admin MFA and reason are required");
            }
        }
    }

    public record ExportArtifact(UUID artifactId, UUID requestId, ExportFormat format,
                                 Instant expiresAt, String downloadCapability, UUID institutionId) {}

    public record ErasureOutcome(RequestStatus status, List<String> deletedOwners,
                                 List<String> anonymizedOwners, List<String> blockedOwners,
                                 List<UUID> tombstoneIds) {}

    public record Transfer(UUID transferId, Region from, Region to, String purpose,
                           String legalBasis, List<String> safeguards, Instant expiresAt,
                           String approvedBy) {}

    public record Breach(UUID breachId, Instant discoveredAt, String risk,
                         String affectedScope, Instant notificationDeadline,
                         String notificationDecision, String approvedBy, List<String> evidenceRefs) {}

    public record AuditEntry(UUID eventId, String action, UUID institutionId,
                             String subjectRef, String actorId, String outcome,
                             Map<String, String> safeDetails, Instant occurredAt) {}

    private static final class MutableRequest {
        private final UUID id = UUID.randomUUID();
        private final RequestCommand command;
        private final Instant createdAt;
        private RequestStatus status = RequestStatus.PENDING_APPROVAL;

        private MutableRequest(RequestCommand command, Instant createdAt) {
            this.command = command;
            this.createdAt = createdAt;
        }

        private RequestView view() {
            return new RequestView(id, command.type(), command.institutionId(), command.subjectRef(), status, createdAt);
        }
    }

    private static final class PersonalData {
        private final UUID id = UUID.randomUUID();
        private final String owner;
        private final UUID institutionId;
        private final String subjectRef;
        private final Policy policy;
        private final Set<String> retainedFields;
        private final Map<String, String> fields;
        private boolean restricted;

        private PersonalData(String owner, UUID institutionId, String subjectRef, Policy policy,
                             Set<String> retainedFields, Map<String, String> fields) {
            this.owner = owner;
            this.institutionId = institutionId;
            this.subjectRef = subjectRef;
            this.policy = policy;
            this.retainedFields = Set.copyOf(retainedFields);
            this.fields = new LinkedHashMap<>(fields);
        }
    }

    private final Clock clock;
    private final Map<String, Policy> policies = new HashMap<>();
    private final Map<UUID, MutableRequest> requests = new LinkedHashMap<>();
    private final Map<String, UUID> requestKeys = new HashMap<>();
    private final Map<UUID, PersonalData> data = new LinkedHashMap<>();
    private final Map<String, UUID> subjectInstitutions = new HashMap<>();
    private final Map<UUID, ExportArtifact> artifacts = new HashMap<>();
    private final Map<String, UUID> artifactKeys = new HashMap<>();
    private final Map<String, String> activeConsents = new HashMap<>();
    private final Map<String, UUID> holds = new HashMap<>();
    private final Map<UUID, Transfer> transfers = new HashMap<>();
    private final List<UUID> tombstones = new ArrayList<>();
    private final List<AuditEntry> audit = new ArrayList<>();

    public PrivacyOperations() {
        this(Clock.systemUTC());
    }

    public PrivacyOperations(Clock clock) {
        this.clock = clock;
    }

    public void registerPolicy(Policy policy) {
        policies.put(policy.id(), policy);
    }

    public UUID registerPersonalData(String owner, UUID institutionId, String subjectRef,
                                     String policyId, Set<String> retainedFields,
                                     Map<String, String> fields) {
        Policy policy = requiredPolicy(policyId);
        if (owner == null || owner.isBlank() || institutionId == null || subjectRef == null || subjectRef.isBlank()) {
            throw new IllegalArgumentException("personal data scope is incomplete");
        }
        UUID previous = subjectInstitutions.putIfAbsent(subjectRef, institutionId);
        if (previous != null && !previous.equals(institutionId)) {
            throw new PrivacyException("subject is outside institution scope");
        }
        PersonalData personalData = new PersonalData(owner, institutionId, subjectRef, policy, retainedFields, fields);
        data.put(personalData.id, personalData);
        return personalData.id;
    }

    public RequestView submit(RequestCommand command) {
        if (command == null || command.idempotencyKey() == null || command.idempotencyKey().isBlank()
                || command.type() == null || command.institutionId() == null || command.subjectRef() == null
                || command.subjectRef().isBlank() || command.verification() == null) {
            throw new IllegalArgumentException("privacy request is incomplete");
        }
        UUID existing = requestKeys.get(command.idempotencyKey());
        if (existing != null) {
            return requests.get(existing).view();
        }
        UUID knownInstitution = subjectInstitutions.get(command.subjectRef());
        if (knownInstitution != null && !knownInstitution.equals(command.institutionId())) {
            throw new PrivacyException("privacy request denied");
        }
        MutableRequest request = new MutableRequest(command, now());
        requests.put(request.id, request);
        requestKeys.put(command.idempotencyKey(), request.id);
        record("privacy-request", command.institutionId(), command.subjectRef(), "self-service", "accepted",
                Map.of("requestType", command.type().name(), "verification", command.verification().name()));
        return request.view();
    }

    public RequestView approve(UUID requestId, Admin admin) {
        admin.requireApprovalAuthority();
        MutableRequest request = requiredRequest(requestId);
        if (request.status == RequestStatus.PENDING_APPROVAL) {
            request.status = RequestStatus.APPROVED;
            record("privacy-approval", request.command.institutionId(), request.command.subjectRef(), admin.actorId(), "approved",
                    Map.of("requestId", request.id.toString()));
        }
        return request.view();
    }

    public RequestView reject(UUID requestId, Admin admin) {
        admin.requireApprovalAuthority();
        MutableRequest request = requiredRequest(requestId);
        if (request.status == RequestStatus.PENDING_APPROVAL) {
            request.status = RequestStatus.REJECTED;
            record("privacy-rejection", request.command.institutionId(), request.command.subjectRef(), admin.actorId(), "rejected",
                    Map.of("requestId", request.id.toString()));
        }
        return request.view();
    }

    public ExportArtifact createExport(UUID requestId, ExportFormat format, Admin admin, String idempotencyKey) {
        admin.requireApprovalAuthority();
        MutableRequest request = requiredRequest(requestId);
        String key = requestId + ":" + idempotencyKey;
        UUID existing = artifactKeys.get(key);
        if (existing != null) return artifacts.get(existing);
        request = approvedRequest(requestId);
        if (request.command.type() != RequestType.ACCESS && request.command.type() != RequestType.PORTABILITY) {
            throw new PrivacyException("request does not produce an export");
        }
        Instant expiresAt = now().plus(Duration.ofMinutes(15));
        String downloadCapability = UUID.randomUUID() + UUID.randomUUID().toString();
        ExportArtifact artifact = new ExportArtifact(UUID.randomUUID(), requestId, format, expiresAt,
                downloadCapability, request.command.institutionId());
        artifacts.put(artifact.artifactId(), artifact);
        artifactKeys.put(key, artifact.artifactId());
        record("export", request.command.institutionId(), request.command.subjectRef(), admin.actorId(), "created",
                Map.of("artifactId", artifact.artifactId().toString(), "format", format.name(), "expiresAt", expiresAt.toString()));
        request.status = RequestStatus.COMPLETED;
        return artifact;
    }

    public String download(ExportArtifact artifact, String downloadCapability) {
        if (artifact == null || !artifact.downloadCapability().equals(downloadCapability) || now().isAfter(artifact.expiresAt())) {
            throw new PrivacyException("download capability is invalid or expired");
        }
        MutableRequest request = requiredRequest(artifact.requestId());
        List<PersonalData> records = recordsFor(request.command.subjectRef(), request.command.institutionId());
        record("export-download", request.command.institutionId(), request.command.subjectRef(), "subject", "completed",
                Map.of("artifactId", artifact.artifactId().toString()));
        return artifact.format() == ExportFormat.JSON ? json(records) : csv(records);
    }

    public void rectify(UUID requestId, Map<String, String> changes, Set<String> permittedFields, Admin admin) {
        admin.requireApprovalAuthority();
        MutableRequest request = approvedRequest(requestId);
        if (request.command.type() != RequestType.RECTIFICATION || changes.isEmpty() || !permittedFields.containsAll(changes.keySet())) {
            throw new PrivacyException("rectification contains a prohibited field");
        }
        for (PersonalData record : recordsFor(request.command.subjectRef(), request.command.institutionId())) {
            changes.forEach((field, value) -> record.fields.put(field, value));
            Map<String, String> details = new LinkedHashMap<>();
            details.put("fields", String.join(",", changes.keySet()));
            changes.forEach((field, value) -> details.put(field + "Hash", hash(value)));
            record("rectification", request.command.institutionId(), request.command.subjectRef(), admin.actorId(), "completed", details);
        }
        request.status = RequestStatus.COMPLETED;
    }

    public void restrict(UUID requestId, Admin admin) {
        admin.requireApprovalAuthority();
        MutableRequest request = approvedRequest(requestId);
        if (request.command.type() != RequestType.RESTRICTION && request.command.type() != RequestType.OBJECTION) {
            throw new PrivacyException("request is not a restriction or objection");
        }
        recordsFor(request.command.subjectRef(), request.command.institutionId()).forEach(record -> record.restricted = true);
        request.status = RequestStatus.COMPLETED;
        record(request.command.type().name().toLowerCase(), request.command.institutionId(), request.command.subjectRef(), admin.actorId(), "completed", Map.of());
    }

    public void withdrawConsent(UUID requestId, Admin admin) {
        admin.requireApprovalAuthority();
        MutableRequest request = approvedRequest(requestId);
        if (request.command.type() != RequestType.CONSENT_WITHDRAWAL) throw new PrivacyException("request is not consent withdrawal");
        activeConsents.remove(request.command.subjectRef());
        request.status = RequestStatus.COMPLETED;
        record("consent-withdrawal", request.command.institutionId(), request.command.subjectRef(), admin.actorId(), "completed", Map.of());
    }

    public void grantConsent(String subjectRef, String purpose, UUID institutionId) {
        if (subjectRef == null || purpose == null || purpose.isBlank() || !institutionId.equals(subjectInstitutions.get(subjectRef))) {
            throw new PrivacyException("consent subject is outside institution scope");
        }
        activeConsents.put(subjectRef, purpose);
        record("consent", institutionId, subjectRef, "subject", "granted", Map.of("purpose", purpose));
    }

    public ErasureOutcome erase(UUID requestId, Admin admin) {
        admin.requireApprovalAuthority();
        MutableRequest request = approvedRequest(requestId);
        if (request.command.type() != RequestType.ERASURE) throw new PrivacyException("request is not erasure");
        if (holds.containsKey(request.command.subjectRef())) {
            request.status = RequestStatus.BLOCKED;
            record("erasure", request.command.institutionId(), request.command.subjectRef(), admin.actorId(), "blocked-by-hold", Map.of());
            return new ErasureOutcome(RequestStatus.BLOCKED, List.of(), List.of(), List.of("audit-service"), List.of());
        }
        List<String> deleted = new ArrayList<>();
        List<String> anonymized = new ArrayList<>();
        List<UUID> subjectTombstones = new ArrayList<>();
        for (PersonalData record : new ArrayList<>(recordsFor(request.command.subjectRef(), request.command.institutionId()))) {
            record.retainedFields.forEach(field -> record.fields.put(field, "ANONYMIZED-" + hash(record.fields.getOrDefault(field, ""))));
            record.fields.keySet().removeIf(field -> !record.retainedFields.contains(field));
            UUID tombstone = UUID.randomUUID();
            tombstones.add(tombstone);
            subjectTombstones.add(tombstone);
            if (record.fields.isEmpty()) {
                data.remove(record.id);
                deleted.add(record.owner);
            } else {
                anonymized.add(record.owner);
            }
        }
        request.status = RequestStatus.COMPLETED;
        record("erasure", request.command.institutionId(), request.command.subjectRef(), admin.actorId(), "completed",
                Map.of("deletedOwners", String.join(",", deleted), "anonymizedOwners", String.join(",", anonymized)));
        return new ErasureOutcome(RequestStatus.COMPLETED, List.copyOf(deleted), List.copyOf(anonymized), List.of(), List.copyOf(subjectTombstones));
    }

    public UUID applyHold(String subjectRef, UUID institutionId, Admin admin, String idempotencyKey) {
        admin.requireApprovalAuthority();
        UUID existing = holds.get(subjectRef);
        if (existing != null) return existing;
        UUID holdId = UUID.randomUUID();
        holds.put(subjectRef, holdId);
        record("legal-hold", institutionId, subjectRef, admin.actorId(), "applied", Map.of("holdId", holdId.toString(), "idempotencyKey", idempotencyKey));
        return holdId;
    }

    public void releaseHold(String subjectRef, UUID institutionId, Admin admin) {
        admin.requireApprovalAuthority();
        UUID holdId = holds.remove(subjectRef);
        if (holdId != null) {
            record("legal-hold", institutionId, subjectRef, admin.actorId(), "released", Map.of("holdId", holdId.toString()));
        }
    }

    public Transfer approveTransfer(Transfer transfer, Admin admin) {
        admin.requireApprovalAuthority();
        if (transfer == null || transfer.from() == transfer.to() || transfer.purpose().isBlank() || transfer.legalBasis().isBlank()
                || transfer.safeguards().isEmpty() || transfer.expiresAt().isBefore(now())) {
            throw new PrivacyException("explicit transfer record is incomplete");
        }
        Transfer approved = new Transfer(transfer.transferId(), transfer.from(), transfer.to(), transfer.purpose(),
                transfer.legalBasis(), List.copyOf(transfer.safeguards()), transfer.expiresAt(), admin.actorId());
        transfers.put(approved.transferId(), approved);
        record("transfer-approval", null, null, admin.actorId(), "approved", Map.of("transferId", approved.transferId().toString()));
        return approved;
    }

    public boolean canTransfer(UUID transferId, Region from, Region to) {
        Transfer transfer = transfers.get(transferId);
        return transfer != null && transfer.from() == from && transfer.to() == to && transfer.expiresAt().isAfter(now());
    }

    public Breach registerBreach(Breach breach, Admin admin) {
        admin.requireApprovalAuthority();
        if (breach == null || breach.affectedScope().isBlank() || breach.evidenceRefs().isEmpty()) {
            throw new PrivacyException("breach evidence is incomplete");
        }
        record("breach-register", null, null, admin.actorId(), "recorded", Map.of("breachId", breach.breachId().toString(), "risk", breach.risk()));
        return breach;
    }

    public boolean optionalProcessingAllowed(String subjectRef) {
        return activeConsents.containsKey(subjectRef) && !recordsFor(subjectRef, subjectInstitutions.get(subjectRef)).stream().anyMatch(record -> record.restricted);
    }

    public List<AuditEntry> auditEntries() {
        return List.copyOf(audit);
    }

    public List<UUID> tombstones() {
        return List.copyOf(tombstones);
    }

    private Policy requiredPolicy(String id) {
        Policy policy = policies.get(id);
        if (policy == null) throw new PrivacyException("active privacy policy is required");
        return policy;
    }

    private MutableRequest requiredRequest(UUID id) {
        MutableRequest request = requests.get(id);
        if (request == null) throw new PrivacyException("privacy request is not visible");
        return request;
    }

    private MutableRequest approvedRequest(UUID id) {
        MutableRequest request = requiredRequest(id);
        if (request.status != RequestStatus.APPROVED && request.status != RequestStatus.IN_PROGRESS && request.status != RequestStatus.BLOCKED) {
            throw new PrivacyException("privacy request is not approved");
        }
        request.status = RequestStatus.IN_PROGRESS;
        return request;
    }

    private List<PersonalData> recordsFor(String subjectRef, UUID institutionId) {
        if (institutionId == null) return List.of();
        return data.values().stream().filter(record -> record.subjectRef.equals(subjectRef) && record.institutionId.equals(institutionId)).toList();
    }

    private void record(String action, UUID institutionId, String subjectRef, String actorId, String outcome, Map<String, String> safeDetails) {
        audit.add(new AuditEntry(UUID.randomUUID(), action, institutionId, subjectRef, actorId, outcome, Map.copyOf(safeDetails), now()));
    }

    private String json(List<PersonalData> records) {
        StringBuilder result = new StringBuilder("[" );
        for (int i = 0; i < records.size(); i++) {
            if (i > 0) result.append(',');
            PersonalData record = records.get(i);
            result.append("{\"owner\":\"").append(escape(record.owner)).append("\",\"fields\":{");
            int field = 0;
            for (Map.Entry<String, String> entry : record.fields.entrySet()) {
                if (field++ > 0) result.append(',');
                result.append("\"").append(escape(entry.getKey())).append("\":\"").append(escape(entry.getValue())).append("\"");
            }
            result.append("}}");
        }
        return result.append(']').toString();
    }

    private String csv(List<PersonalData> records) {
        StringBuilder result = new StringBuilder("owner,field,value\n");
        records.forEach(record -> record.fields.forEach((field, value) -> result.append(record.owner).append(',').append(field).append(',').append(escape(value)).append('\n')));
        return result.toString();
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }

    private static String hash(String value) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private Instant now() {
        return clock.instant();
    }

    public static final class PrivacyException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public PrivacyException(String message) {
            super(message);
        }
    }
}
