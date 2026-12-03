package com.subhrodip.placementportal.audit.privacy;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.context.annotation.Value;
import io.micronaut.http.HttpStatus;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Singleton
public final class PrivacyRuntimeService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final DataSource dataSource;
    private final Clock clock;
    private final String mfaAssuranceSource;
    private final PrivateArtifactStore artifactStore;

    public PrivacyRuntimeService(DataSource dataSource,
                                 @Value("${placementportal.security.mfa-assurance-source:}") String mfaAssuranceSource,
                                 PrivateArtifactStore artifactStore) {
        this(dataSource, Clock.systemUTC(), mfaAssuranceSource, artifactStore);
    }

    PrivacyRuntimeService(DataSource dataSource, Clock clock, String mfaAssuranceSource) {
        this(dataSource, clock, mfaAssuranceSource, new UnavailablePrivateArtifactStore());
    }

    PrivacyRuntimeService(DataSource dataSource, Clock clock, String mfaAssuranceSource,
                          PrivateArtifactStore artifactStore) {
        this.dataSource = dataSource;
        this.clock = clock;
        this.mfaAssuranceSource = mfaAssuranceSource == null ? "" : mfaAssuranceSource;
        this.artifactStore = artifactStore;
    }

    public PrivacyDtos.VerificationView verify(PrivacyDtos.VerificationCommand command,
                                               String idempotencyKey,
                                               Authentication authentication,
                                               UUID correlationId) {
        Principal principal = principal(authentication);
        if (command == null || command.institutionId() == null || command.challengeId() == null
                || idempotencyKey == null || idempotencyKey.length() < 8 || idempotencyKey.length() > 128) {
            throw invalid("privacy verification is incomplete");
        }
        requireSelfService(authentication, command.institutionId());
        Object verifiedClaim = authentication.getAttributes().get("privacy_subject_verified");
        Object challengeClaim = authentication.getAttributes().get("privacy_challenge_id");
        Object expiryClaim = authentication.getAttributes().get("privacy_verification_expires_at");
        Instant proofExpiry = parseInstant(expiryClaim);
        if (!"true".equalsIgnoreCase(String.valueOf(verifiedClaim))
                || challengeClaim == null || !command.challengeId().toString().equals(challengeClaim.toString())
                || proofExpiry == null || !proofExpiry.isAfter(clock.instant())) {
            throw new PrivacyRuntimeException(HttpStatus.FORBIDDEN, "PRIVACY_VERIFICATION_REQUIRED",
                    "verified subject authority is required");
        }
        Instant now = clock.instant();
        Instant expiresAt = now.plus(Duration.ofMinutes(15));
        String operation = "privacy.verify-subject";
        String intentHash = digest(command.institutionId() + "|" + principal.issuer() + "|"
                + principal.subject() + "|" + command.challengeId());
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            UUID existing = existingIdempotency(connection, operation, command.institutionId(), idempotencyKey,
                    intentHash);
            PrivacyDtos.VerificationView response;
            if (existing != null) {
                connection.rollback();
                response = findVerification(connection, existing);
            } else {
                UUID verificationId = UUID.randomUUID();
                int inserted;
                try (PreparedStatement statement = connection.prepareStatement("""
                        insert into privacy_verifications(verification_id, institution_id, issuer, subject_ref,
                          challenge_id, status, expires_at, created_at)
                        values (?, ?, ?, ?, ?, 'VERIFIED', ?, ?)
                        on conflict (institution_id, issuer, subject_ref, challenge_id) do nothing
                        """)) {
                    statement.setObject(1, verificationId);
                    statement.setObject(2, command.institutionId());
                    statement.setString(3, principal.issuer());
                    statement.setString(4, principal.subject());
                    statement.setObject(5, command.challengeId());
                    statement.setTimestamp(6, Timestamp.from(expiresAt));
                    statement.setTimestamp(7, Timestamp.from(now));
                    inserted = statement.executeUpdate();
                }
                if (inserted == 0) {
                    verificationId = findVerificationByChallenge(connection, command.institutionId(), principal,
                            command.challengeId());
                }
                claimIdempotency(connection, operation, command.institutionId(), idempotencyKey, intentHash,
                        verificationId);
                if (inserted != 0) {
                    recordAudit(connection, "privacy-verification", command.institutionId(), principal.subject(), principal,
                            "SUCCESS", null, correlationId);
                }
                connection.commit();
                response = inserted == 0 ? findVerification(connection, verificationId)
                        : new PrivacyDtos.VerificationView(verificationId, command.institutionId(), "VERIFIED", expiresAt);
            }
            return response;
        } catch (SQLException exception) {
            throw unavailable(exception);
        }
    }

    public PrivacyDtos.RequestView submit(PrivacyOperations.RequestType type,
                                          PrivacyDtos.RequestCommand command,
                                          String idempotencyKey,
                                          Authentication authentication,
                                          UUID correlationId) {
        requireSelfService(authentication, command == null ? null : command.institutionId());
        if (type == null || command.verificationId() == null
                || idempotencyKey == null || idempotencyKey.length() < 8 || idempotencyKey.length() > 128) {
            throw invalid("privacy request is incomplete");
        }
        if (command.type() != null && !type.name().equals(command.type())) {
            throw invalid("privacy request type does not match route");
        }
        Principal principal = principal(authentication);
        Instant now = clock.instant();
        String subject = principal.subject();
        String hash = digest(type.name() + "|" + command.institutionId() + "|" + subject + "|" + command.verificationId());
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            ensurePolicy(connection, command.institutionId());
            ensureVerification(connection, command.institutionId(), principal, command.verificationId());
            if (type == PrivacyOperations.RequestType.ERASURE) {
                ensureNoActiveHold(connection, command.institutionId(), subject);
            }
            PrivacyDtos.RequestView response = findByKey(connection, "privacy.request." + type.name(), "SELF_SERVICE",
                    command.institutionId(), idempotencyKey);
            if (response != null) {
                if (!hash.equals(existingIntentHash(connection, response.requestId()))) {
                    throw conflict("idempotency key was reused with different intent");
                }
                connection.rollback();
            } else {
                UUID requestId = UUID.randomUUID();
                int inserted;
                try (PreparedStatement statement = connection.prepareStatement("""
                        insert into privacy_requests(request_id, operation, principal_scope, institution_id,
                          idempotency_key, intent_hash, type, verification_id, subject_ref, verification, status, created_at)
                        values (?, ?, 'SELF_SERVICE', ?, ?, ?, ?, ?, ?, 'SUBJECT_VERIFIED', 'PENDING_APPROVAL', ?)
                        on conflict (operation, principal_scope, institution_id, idempotency_key) do nothing
                        """)) {
                    statement.setObject(1, requestId);
                    statement.setString(2, "privacy.request." + type.name());
                    statement.setObject(3, command.institutionId());
                    statement.setString(4, idempotencyKey);
                    statement.setString(5, hash);
                    statement.setString(6, type.name());
                    statement.setObject(7, command.verificationId());
                    statement.setString(8, subject);
                    statement.setTimestamp(9, Timestamp.from(now));
                    inserted = statement.executeUpdate();
                }
                if (inserted == 0) {
                    response = findByKey(connection, "privacy.request." + type.name(),
                            "SELF_SERVICE", command.institutionId(), idempotencyKey);
                    if (response == null || !hash.equals(existingIntentHash(connection, response.requestId()))) {
                        throw conflict("idempotency key was reused with different intent");
                    }
                    connection.rollback();
                } else {
                    recordAudit(connection, "privacy-request", command.institutionId(), subject, principal, "SUCCESS", null,
                            correlationId);
                    response = find(connection, requestId);
                    connection.commit();
                }
            }
            return response;
        } catch (SQLException exception) {
            throw unavailable(exception);
        }
    }

    public PrivacyDtos.RequestView status(UUID requestId, Authentication authentication, UUID correlationId) {
        Principal principal = principal(authentication);
        try (Connection connection = dataSource.getConnection()) {
            PrivacyDtos.RequestView view = find(connection, requestId);
            if (view == null || !sameSubjectOrAdmin(principal, view)) {
                throw notFound();
            }
            recordAudit(connection, "privacy-status", view.institutionId(), view.subjectRef(), principal, "SUCCESS", null,
                    correlationId);
            return view;
        } catch (SQLException exception) {
            throw unavailable(exception);
        }
    }

    public PrivacyDtos.Outcome withdrawConsent(PrivacyDtos.ConsentWithdrawalCommand command,
                                               Authentication authentication, String idempotencyKey,
                                               UUID correlationId) {
        Principal principal = principal(authentication);
        if (command == null || command.institutionId() == null || command.consentId() == null
                || command.purpose() == null || command.purpose().isBlank()
                || idempotencyKey == null || idempotencyKey.length() < 8 || idempotencyKey.length() > 128) {
            throw invalid("consent withdrawal is incomplete");
        }
        requireSelfService(authentication, command.institutionId());
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            ensurePolicy(connection, command.institutionId());
            if (!hasActiveVerification(connection, command.institutionId(), principal)) {
                throw new PrivacyRuntimeException(HttpStatus.FORBIDDEN, "PRIVACY_VERIFICATION_REQUIRED",
                        "verified subject authority is required");
            }
            UUID operationId = UUID.randomUUID();
            UUID duplicate = claimIdempotency(connection, "privacy.consent.withdraw",
                    command.institutionId(), idempotencyKey,
                    digest(command.institutionId() + "|" + command.consentId() + "|" + command.purpose()
                            + "|" + principal.subject()), operationId);
            PrivacyDtos.Outcome response;
            if (duplicate != null) {
                connection.rollback();
                response = new PrivacyDtos.Outcome(duplicate, command.institutionId(), "DUPLICATE", correlationId,
                        clock.instant());
            } else {
                try (PreparedStatement statement = connection.prepareStatement("""
                        update privacy_consents set status = 'WITHDRAWN'
                        where consent_id = ? and institution_id = ? and subject_ref = ? and purpose = ?
                        """)) {
                    statement.setObject(1, command.consentId());
                    statement.setObject(2, command.institutionId());
                    statement.setString(3, principal.subject());
                    statement.setString(4, command.purpose());
                    if (statement.executeUpdate() != 1) {
                        throw notFound();
                    }
                }
                recordAudit(connection, "privacy-consent-withdrawal", command.institutionId(), principal.subject(),
                        principal, "SUCCESS", null, correlationId);
                response = new PrivacyDtos.Outcome(operationId, command.institutionId(), "COMPLETED",
                        correlationId, clock.instant());
                connection.commit();
            }
            return response;
        } catch (SQLException exception) {
            throw unavailable(exception);
        }
    }

    public PrivacyDtos.RequestView decide(UUID requestId, boolean approve, PrivacyDtos.AdminCommand command,
                                          Authentication authentication, String reason, UUID correlationId,
                                          String idempotencyKey) {
        Principal principal = requireAdmin(authentication, reason, command == null ? null : command.institutionId());
        if (idempotencyKey == null || idempotencyKey.length() < 8) {
            throw invalid("idempotency key is required");
        }
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            PrivacyDtos.RequestView view = find(connection, requestId);
            if (view == null || !view.institutionId().equals(command.institutionId())) {
                throw notFound();
            }
            String status = approve ? "APPROVED" : "REJECTED";
            String operation = approve ? "privacy.request.approve" : "privacy.request.reject";
            if (approve && PrivacyOperations.RequestType.ERASURE.name().equals(view.type())) {
                ensureNoActiveHold(connection, command.institutionId(), view.subjectRef());
            }
            UUID duplicate = claimIdempotency(connection, operation, command.institutionId(), idempotencyKey,
                    digest(requestId + "|" + command.institutionId() + "|" + status), requestId);
            PrivacyDtos.RequestView response;
            if (duplicate != null) {
                connection.rollback();
                response = find(connection, requestId);
            } else {
                try (PreparedStatement statement = connection.prepareStatement(
                        "update privacy_requests set status = ?, completed_at = case when ? = 'REJECTED' then ? else completed_at end where request_id = ? and status = 'PENDING_APPROVAL'")) {
                    statement.setString(1, status);
                    statement.setString(2, status);
                    statement.setTimestamp(3, Timestamp.from(clock.instant()));
                    statement.setObject(4, requestId);
                    if (statement.executeUpdate() != 1) {
                        throw conflict("privacy request is no longer pending");
                    }
                }
                if (approve && PrivacyOperations.RequestType.ERASURE.name().equals(view.type())) {
                    insertTombstone(connection, requestId, command.institutionId(), view.subjectRef());
                }
                recordAudit(connection, approve ? "privacy-approval" : "privacy-rejection", view.institutionId(),
                        view.subjectRef(), principal, "SUCCESS", reason, correlationId);
                response = find(connection, requestId);
                connection.commit();
            }
            return response;
        } catch (SQLException exception) {
            throw unavailable(exception);
        }
    }

    public PrivacyDtos.ArtifactView export(UUID requestId, PrivacyDtos.ExportCommand command,
                                           Authentication authentication, String reason, String idempotencyKey,
                                           UUID correlationId) {
        Principal principal = requireAdmin(authentication, reason, command == null ? null : command.institutionId());
        if (command.format() == null
                || !SetFormats.supported(command.format()) || idempotencyKey == null || idempotencyKey.length() < 8) {
            throw invalid("export command is incomplete");
        }
        UUID storedArtifactId = null;
        String storedFormat = null;
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            PrivacyDtos.RequestView request = find(connection, requestId);
            if (request == null || !request.institutionId().equals(command.institutionId())
                    || !("APPROVED".equals(request.status()) || "IN_PROGRESS".equals(request.status()))) {
                throw notFound();
            }
            PrivacyDtos.ArtifactView existing = artifactByRequest(connection, requestId);
            PrivacyDtos.ArtifactView response;
            if (existing != null) {
                connection.rollback();
                response = existing;
            } else {
                UUID artifactId = UUID.randomUUID();
                Instant expiresAt = clock.instant().plus(Duration.ofMinutes(15));
                String capability = UUID.randomUUID() + UUID.randomUUID().toString();
                UUID duplicate = claimIdempotency(connection, "privacy.request.export", command.institutionId(), idempotencyKey,
                        digest(requestId + "|" + command.institutionId() + "|" + command.format()), artifactId);
                if (duplicate != null) {
                    connection.rollback();
                    response = artifactByRequest(connection, requestId);
                } else {
                    try (PreparedStatement statement = connection.prepareStatement("""
                            insert into privacy_artifacts(artifact_id, request_id, institution_id, format, expires_at, download_capability)
                            values (?, ?, ?, ?, ?, ?)
                            """)) {
                        statement.setObject(1, artifactId);
                        statement.setObject(2, requestId);
                        statement.setObject(3, command.institutionId());
                        statement.setString(4, command.format());
                        statement.setTimestamp(5, Timestamp.from(expiresAt));
                        statement.setString(6, capability);
                        statement.executeUpdate();
                    }
                    byte[] content = exportContent(request, artifactId, expiresAt, command.format());
                    storedArtifactId = artifactId;
                    storedFormat = command.format();
                    artifactStore.put(artifactId, content, command.format());
                    recordAudit(connection, "privacy-export", request.institutionId(), request.subjectRef(), principal, "SUCCESS",
                            reason, correlationId);
                    response = new PrivacyDtos.ArtifactView(artifactId, requestId, command.format(), expiresAt, capability,
                            command.institutionId());
                    connection.commit();
                }
            }
            return response;
        } catch (SQLException exception) {
            cleanupStoredArtifact(storedArtifactId, storedFormat);
            throw unavailable(exception);
        } catch (PrivacyRuntimeException exception) {
            cleanupStoredArtifact(storedArtifactId, storedFormat);
            throw exception;
        }
    }

    private void cleanupStoredArtifact(UUID artifactId, String format) {
        if (artifactId == null) {
            return;
        }
        try {
            artifactStore.delete(artifactId, format);
        } catch (PrivacyRuntimeException ignored) {
            // The original failure remains fail-closed; reconciliation can retry cleanup.
        }
    }

    public byte[] download(UUID requestId, UUID artifactId, String capability, Authentication authentication,
                           UUID correlationId) {
        Principal principal = principal(authentication);
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement("""
                select a.institution_id, a.download_capability, a.expires_at, a.format, r.subject_ref
                from privacy_artifacts a join privacy_requests r on r.request_id = a.request_id
                where a.artifact_id = ? and a.request_id = ?
                """)) {
            statement.setObject(1, artifactId);
            statement.setObject(2, requestId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) throw notFound();
                UUID institutionId = (UUID) result.getObject("institution_id");
                Instant expiresAt = result.getTimestamp("expires_at").toInstant();
                String subjectRef = result.getString("subject_ref");
                String format = result.getString("format");
                if (!constantTime(capability, result.getString("download_capability")) || !expiresAt.isAfter(clock.instant())
                        || (!principal.subject().equals(subjectRef) && !principal.superAdmin())
                        || !institutionMatches(principal, institutionId)) {
                    throw new PrivacyRuntimeException(HttpStatus.GONE, "PRIVACY_ARTIFACT_EXPIRED", "artifact is unavailable");
                }
                byte[] content = artifactStore.get(artifactId, format);
                try (PreparedStatement update = connection.prepareStatement(
                        "update privacy_artifacts set downloaded_at = ? where artifact_id = ?")) {
                    update.setTimestamp(1, Timestamp.from(clock.instant()));
                    update.setObject(2, artifactId);
                    update.executeUpdate();
                }
                recordAudit(connection, "privacy-export-download", institutionId, subjectRef, principal, "SUCCESS", null,
                        correlationId);
                return content;
            }
        } catch (SQLException exception) {
            throw unavailable(exception);
        }
    }

    public PrivacyDtos.Outcome governance(String operation, PrivacyDtos.GovernanceCommand command,
                                          Authentication authentication, String reason, String idempotencyKey,
                                          UUID correlationId) {
        Principal principal = requireAdmin(authentication, reason, command == null ? null : command.institutionId());
        if (idempotencyKey == null || idempotencyKey.length() < 8) {
            throw invalid("governance command is incomplete");
        }
        if (!SetOperations.allowed(operation)) {
            throw invalid("unsupported governance operation");
        }
        if (command.record() == null) {
            throw invalid("governance record is required");
        }
        ensureRecordInstitutionScope(command.institutionId(), command.record());
        final String recordJson;
        try {
            recordJson = JSON.writeValueAsString(command.record());
        } catch (JsonProcessingException exception) {
            throw invalid("governance record is not serializable");
        }
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            UUID operationId = UUID.randomUUID();
            UUID duplicate = claimIdempotency(connection, "privacy.admin." + operation, command.institutionId(), idempotencyKey,
                    digest(operation + "|" + command.institutionId() + "|" + String.valueOf(command.record())), operationId);
            PrivacyDtos.Outcome response;
            if (duplicate != null) {
                connection.rollback();
                response = new PrivacyDtos.Outcome(duplicate, command.institutionId(), "DUPLICATE", correlationId, clock.instant());
            } else {
                if ("privacy-holds".equals(operation)) {
                    recordHold(connection, command.institutionId(), command.record(), principal);
                } else if ("privacy-policies".equals(operation)) {
                    recordPolicy(connection, command.institutionId(), command.record());
                }
                try (PreparedStatement statement = connection.prepareStatement("""
                        insert into privacy_governance_records(operation_id, operation, institution_id, record_json,
                          actor_subject_hash, reason_hash, recorded_at)
                        values (?, ?, ?, ?, ?, ?, ?)
                        """)) {
                    statement.setObject(1, operationId);
                    statement.setString(2, operation);
                    statement.setObject(3, command.institutionId());
                    statement.setString(4, recordJson);
                    statement.setString(5, digest(principal.subject()));
                    statement.setString(6, digest(reason));
                    statement.setTimestamp(7, Timestamp.from(clock.instant()));
                    statement.executeUpdate();
                }
                recordAudit(connection, operation, command.institutionId(), null, principal, "SUCCESS", reason, correlationId);
                response = new PrivacyDtos.Outcome(operationId, command.institutionId(), "COMPLETED", correlationId, clock.instant());
                connection.commit();
            }
            return response;
        } catch (SQLException exception) {
            throw unavailable(exception);
        }
    }

    private static void ensureRecordInstitutionScope(UUID institutionId, Object value) {
        if (value instanceof Map<?, ?> record) {
            Object recordInstitution = record.get("institutionId");
            if (recordInstitution != null && !institutionId.toString().equals(recordInstitution.toString())) {
                throw new PrivacyRuntimeException(HttpStatus.FORBIDDEN, "PRIVACY_SCOPE_DENIED",
                        "privacy record institution scope does not match command scope");
            }
        }
    }

    private void ensurePolicy(Connection connection, UUID institutionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select 1 from privacy_policies where institution_id = ? and active limit 1")) {
            statement.setObject(1, institutionId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) throw new PrivacyRuntimeException(HttpStatus.FORBIDDEN, "PRIVACY_POLICY_MISSING", "active privacy policy is required");
            }
        }
    }

    private byte[] exportContent(PrivacyDtos.RequestView request, UUID artifactId, Instant expiresAt, String format) {
        String subject = jsonEscape(request.subjectRef());
        String requestId = request.requestId().toString();
        if ("CSV".equals(format)) {
            return ("requestId,institutionId,subjectRef,type,status,artifactId,expiresAt\n"
                    + requestId + "," + request.institutionId() + "," + csvEscape(request.subjectRef()) + ","
                    + request.type() + "," + request.status() + "," + artifactId + "," + expiresAt + "\n")
                    .getBytes(StandardCharsets.UTF_8);
        }
        return ("{\"requestId\":\"" + requestId + "\",\"institutionId\":\"" + request.institutionId()
                + "\",\"subjectRef\":\"" + subject + "\",\"type\":\"" + request.type() + "\",\"status\":\""
                + request.status() + "\",\"artifactId\":\"" + artifactId + "\",\"expiresAt\":\"" + expiresAt + "\"}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static String csvEscape(String value) {
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private static String jsonEscape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private void ensureVerification(Connection connection, UUID institutionId, Principal principal,
                                    UUID verificationId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                select 1 from privacy_verifications
                where verification_id = ? and institution_id = ? and issuer = ? and subject_ref = ?
                  and status = 'VERIFIED' and expires_at > ?
                """)) {
            statement.setObject(1, verificationId);
            statement.setObject(2, institutionId);
            statement.setString(3, principal.issuer());
            statement.setString(4, principal.subject());
            statement.setTimestamp(5, Timestamp.from(clock.instant()));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new PrivacyRuntimeException(HttpStatus.FORBIDDEN, "PRIVACY_VERIFICATION_REQUIRED",
                            "verified subject authority is required");
                }
            }
        }
    }

    private boolean hasActiveVerification(Connection connection, UUID institutionId, Principal principal)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                select 1 from privacy_verifications
                where institution_id = ? and issuer = ? and subject_ref = ?
                  and status = 'VERIFIED' and expires_at > ?
                limit 1
                """)) {
            statement.setObject(1, institutionId);
            statement.setString(2, principal.issuer());
            statement.setString(3, principal.subject());
            statement.setTimestamp(4, Timestamp.from(clock.instant()));
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private void ensureNoActiveHold(Connection connection, UUID institutionId, String subjectRef) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                select 1 from privacy_holds where institution_id = ? and subject_ref = ? and status = 'ACTIVE' limit 1
                """)) {
            statement.setObject(1, institutionId);
            statement.setString(2, subjectRef);
            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    throw new PrivacyRuntimeException(HttpStatus.CONFLICT, "PRIVACY_LEGAL_HOLD",
                            "legal hold blocks erasure");
                }
            }
        }
    }

    private void insertTombstone(Connection connection, UUID requestId, UUID institutionId, String subjectRef)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into privacy_tombstones(tombstone_id, institution_id, subject_ref_hash, request_id, created_at)
                values (?, ?, ?, ?, ?)
                """)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, institutionId);
            statement.setString(3, digest(subjectRef));
            statement.setObject(4, requestId);
            statement.setTimestamp(5, Timestamp.from(clock.instant()));
            statement.executeUpdate();
        }
    }

    private void recordHold(Connection connection, UUID institutionId, Object value, Principal principal)
            throws SQLException {
        if (!(value instanceof Map<?, ?> record)) {
            throw invalid("legal hold record is required");
        }
        Object recordInstitution = record.get("institutionId");
        if (recordInstitution != null && !institutionId.toString().equals(recordInstitution.toString())) {
            throw new PrivacyRuntimeException(HttpStatus.FORBIDDEN, "PRIVACY_SCOPE_DENIED",
                    "privacy record institution scope does not match command scope");
        }
        String subjectRef = text(record.get("subjectRef"));
        String holdReason = text(record.get("reason"));
        if (subjectRef == null || holdReason == null || subjectRef.length() > 128 || holdReason.length() > 500) {
            throw invalid("legal hold record is incomplete");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into privacy_holds(hold_id, institution_id, subject_ref, reason, status, applied_by, applied_at)
                values (?, ?, ?, ?, 'ACTIVE', ?, ?)
                """)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, institutionId);
            statement.setString(3, subjectRef);
            statement.setString(4, holdReason);
            statement.setString(5, principal.subject());
            statement.setTimestamp(6, Timestamp.from(clock.instant()));
            statement.executeUpdate();
        }
    }

    private void recordPolicy(Connection connection, UUID institutionId, Object value) throws SQLException {
        if (!(value instanceof Map<?, ?> record)) {
            throw invalid("privacy policy record is required");
        }
        String policyId = text(record.get("policyId"));
        String purpose = text(record.get("purpose"));
        String noticeVersion = text(record.get("noticeVersion"));
        String retentionClass = text(record.get("retentionClass"));
        Object legalBases = record.get("legalBases");
        Object consentRequired = record.get("consentRequired");
        Object active = record.get("active");
        if (policyId == null || purpose == null || noticeVersion == null || retentionClass == null
                || !(legalBases instanceof Collection<?> bases) || bases.isEmpty()
                || !(consentRequired instanceof Boolean) || !Boolean.TRUE.equals(active)) {
            throw invalid("privacy policy record is incomplete");
        }
        String legalBasis = bases.stream().map(Object::toString).map(String::trim).filter(valueText -> !valueText.isBlank())
                .reduce((left, right) -> left + "," + right).orElseThrow(() -> invalid("legal basis is required"));
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into privacy_policies(policy_id, institution_id, purpose, legal_basis, notice_version,
                  retention_class, consent_required, active, recorded_at)
                values (?, ?, ?, ?, ?, ?, ?, true, ?)
                on conflict (institution_id, policy_id) do update set purpose = excluded.purpose,
                  legal_basis = excluded.legal_basis, notice_version = excluded.notice_version,
                  retention_class = excluded.retention_class, consent_required = excluded.consent_required,
                  active = true, recorded_at = excluded.recorded_at
                """)) {
            statement.setString(1, policyId);
            statement.setObject(2, institutionId);
            statement.setString(3, purpose);
            statement.setString(4, legalBasis);
            statement.setString(5, noticeVersion);
            statement.setString(6, retentionClass);
            statement.setBoolean(7, (Boolean) consentRequired);
            statement.setTimestamp(8, Timestamp.from(clock.instant()));
            statement.executeUpdate();
        }
    }

    private static String text(Object value) {
        return value == null ? null : value.toString().trim();
    }

    private PrivacyDtos.RequestView find(Connection connection, UUID requestId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                select request_id, idempotency_key, type, institution_id, subject_ref, verification, status, created_at, completed_at
                from privacy_requests where request_id = ?
                """)) {
            statement.setObject(1, requestId);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? view(result) : null;
            }
        }
    }

    private PrivacyDtos.RequestView findByKey(Connection connection, String operation, String scope, UUID institutionId,
                                               String key) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                select request_id, idempotency_key, type, institution_id, subject_ref, verification, status, created_at, completed_at
                from privacy_requests where operation = ? and principal_scope = ? and institution_id = ? and idempotency_key = ?
                """)) {
            statement.setString(1, operation);
            statement.setString(2, scope);
            statement.setObject(3, institutionId);
            statement.setString(4, key);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? view(result) : null;
            }
        }
    }

    private String existingIntentHash(Connection connection, UUID requestId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("select intent_hash from privacy_requests where request_id = ?")) {
            statement.setObject(1, requestId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) throw notFound();
                return result.getString(1);
            }
        }
    }

    private PrivacyDtos.ArtifactView artifactByRequest(Connection connection, UUID requestId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("select artifact_id, institution_id, format, expires_at, download_capability from privacy_artifacts where request_id = ?")) {
            statement.setObject(1, requestId);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? new PrivacyDtos.ArtifactView((UUID) result.getObject("artifact_id"), requestId,
                        result.getString("format"), result.getTimestamp("expires_at").toInstant(),
                        result.getString("download_capability"), (UUID) result.getObject("institution_id")) : null;
            }
        }
    }

    private UUID existingIdempotency(Connection connection, String operation, UUID institutionId, String key,
                                     String intentHash) throws SQLException {
        UUID response = null;
        try (PreparedStatement query = connection.prepareStatement("""
                select intent_hash, response_id from privacy_idempotency
                where operation = ? and principal_scope = 'INSTITUTION' and institution_id = ? and idempotency_key = ?
                """)) {
            query.setString(1, operation);
            query.setObject(2, institutionId);
            query.setString(3, key);
            try (ResultSet result = query.executeQuery()) {
                if (result.next()) {
                    if (!intentHash.equals(result.getString("intent_hash"))) {
                        throw conflict("idempotency key was reused with different intent");
                    }
                    response = (UUID) result.getObject("response_id");
                }
            }
        }
        return response;
    }

    private PrivacyDtos.VerificationView findVerification(Connection connection, UUID verificationId) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("""
                select verification_id, institution_id, status, expires_at
                from privacy_verifications where verification_id = ?
                """)) {
            query.setObject(1, verificationId);
            try (ResultSet result = query.executeQuery()) {
                if (!result.next()) {
                    throw notFound();
                }
                return new PrivacyDtos.VerificationView((UUID) result.getObject("verification_id"),
                        (UUID) result.getObject("institution_id"), result.getString("status"),
                        result.getTimestamp("expires_at").toInstant());
            }
        }
    }

    private UUID findVerificationByChallenge(Connection connection, UUID institutionId, Principal principal,
                                             UUID challengeId) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("""
                select verification_id from privacy_verifications
                where institution_id = ? and issuer = ? and subject_ref = ? and challenge_id = ?
                """)) {
            query.setObject(1, institutionId);
            query.setString(2, principal.issuer());
            query.setString(3, principal.subject());
            query.setObject(4, challengeId);
            try (ResultSet result = query.executeQuery()) {
                if (!result.next()) {
                    throw unavailable(new SQLException("verification disappeared after conflict"));
                }
                return (UUID) result.getObject("verification_id");
            }
        }
    }

    private UUID claimIdempotency(Connection connection, String operation, UUID institutionId, String key,
                                  String intentHash, UUID responseId) throws SQLException {
        UUID previous = existingIdempotency(connection, operation, institutionId, key, intentHash);
        if (previous != null) {
            return previous;
        }
        Savepoint savepoint = connection.setSavepoint();
        try (PreparedStatement insert = connection.prepareStatement("""
                insert into privacy_idempotency(operation, principal_scope, institution_id, idempotency_key,
                  intent_hash, response_id, created_at) values (?, 'INSTITUTION', ?, ?, ?, ?, ?)
                """)) {
            insert.setString(1, operation);
            insert.setObject(2, institutionId);
            insert.setString(3, key);
            insert.setString(4, intentHash);
            insert.setObject(5, responseId);
            insert.setTimestamp(6, Timestamp.from(clock.instant()));
            insert.executeUpdate();
        } catch (SQLException exception) {
            if (!"23505".equals(exception.getSQLState())) {
                throw exception;
            }
            connection.rollback(savepoint);
            UUID existing = existingIdempotency(connection, operation, institutionId, key, intentHash);
            if (existing != null) {
                return existing;
            }
            throw exception;
        }
        return null;
    }

    private static PrivacyDtos.RequestView view(ResultSet result) throws SQLException {
        Timestamp completed = result.getTimestamp("completed_at");
        return new PrivacyDtos.RequestView((UUID) result.getObject("request_id"), result.getString("idempotency_key"),
                result.getString("type"), (UUID) result.getObject("institution_id"), result.getString("subject_ref"),
                result.getString("verification"), result.getString("status"), result.getTimestamp("created_at").toInstant(),
                completed == null ? null : completed.toInstant());
    }

    private void recordAudit(Connection connection, String action, UUID institutionId, String subjectRef, Principal principal,
                             String outcome, String reason, UUID correlationId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into privacy_audit(audit_id, action, institution_id, subject_ref_hash, actor_issuer,
                  actor_subject_hash, outcome, reason_hash, correlation_id, occurred_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setString(2, action);
            statement.setObject(3, institutionId);
            statement.setString(4, subjectRef == null ? null : digest(subjectRef));
            statement.setString(5, principal.issuer());
            statement.setString(6, digest(principal.subject()));
            statement.setString(7, outcome);
            statement.setString(8, reason == null ? null : digest(reason));
            statement.setObject(9, correlationId);
            statement.setTimestamp(10, Timestamp.from(clock.instant()));
            statement.executeUpdate();
        }
    }

    private Principal principal(Authentication authentication) {
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()) {
            throw new PrivacyRuntimeException(HttpStatus.UNAUTHORIZED, "INVALID_TOKEN", "authenticated subject is required");
        }
        Object issuerValue = authentication.getAttributes().get("iss");
        if (issuerValue == null || issuerValue.toString().isBlank()) {
            throw new PrivacyRuntimeException(HttpStatus.UNAUTHORIZED, "INVALID_TOKEN", "trusted issuer is required");
        }
        boolean admin = authentication.getRoles().stream().anyMatch("platform-super-admin"::equals)
                || roleClaim(authentication.getAttributes().get("realm_access"));
        Object mfa = authentication.getAttributes().get("mfa_assurance");
        Object source = authentication.getAttributes().get("mfa_assurance_source");
        boolean mfaRecent = "MFA_RECENT".equals(String.valueOf(mfa))
                && source != null && source.toString().equals(mfaAssuranceSource);
        return new Principal(issuerValue.toString(), authentication.getName(), admin, mfaRecent,
                institutionClaim(authentication.getAttributes().get("institution_id")));
    }

    private void requireSelfService(Authentication authentication, UUID institutionId) {
        Principal principal = principal(authentication);
        if (institutionId == null || principal.institutionId() == null
                || !principal.institutionId().equals(institutionId)) {
            throw new PrivacyRuntimeException(HttpStatus.FORBIDDEN, "PRIVACY_SCOPE_DENIED",
                    "authenticated institution scope is required");
        }
    }

    private Principal requireAdmin(Authentication authentication, String reason, UUID institutionId) {
        Principal principal = principal(authentication);
        if (!principal.superAdmin() || !principal.mfaRecent() || mfaAssuranceSource.isBlank() || reason == null || reason.isBlank()
                || institutionId == null) {
            throw new PrivacyRuntimeException(HttpStatus.FORBIDDEN, "PRIVACY_AUTHORIZATION_DENIED", "privacy authorization denied");
        }
        return principal;
    }

    private boolean sameSubjectOrAdmin(Principal principal, PrivacyDtos.RequestView view) {
        return institutionMatches(principal, view.institutionId())
                && (principal.superAdmin() || principal.subject().equals(view.subjectRef()));
    }

    private static boolean institutionMatches(Principal principal, UUID institutionId) {
        return principal.institutionId() != null && principal.institutionId().equals(institutionId);
    }

    private static UUID institutionClaim(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value.toString());
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static Instant parseInstant(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value.toString());
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static boolean roleClaim(Object value) {
        if (!(value instanceof Map<?, ?> map) || !(map.get("roles") instanceof Collection<?> roles)) return false;
        return roles.stream().anyMatch("platform-super-admin"::equals);
    }

    private static boolean constantTime(String left, String right) {
        if (left == null || right == null) return false;
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8));
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static PrivacyRuntimeException invalid(String message) {
        return new PrivacyRuntimeException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_PRIVACY_REQUEST", message);
    }

    private static PrivacyRuntimeException conflict(String message) {
        return new PrivacyRuntimeException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", message);
    }

    private static PrivacyRuntimeException notFound() {
        return new PrivacyRuntimeException(HttpStatus.NOT_FOUND, "PRIVACY_NOT_FOUND", "privacy record is not available");
    }

    private static PrivacyRuntimeException unavailable(SQLException exception) {
        return new PrivacyRuntimeException(HttpStatus.SERVICE_UNAVAILABLE, "PRIVACY_DEPENDENCY_UNAVAILABLE", "privacy dependency unavailable");
    }

    private record Principal(String issuer, String subject, boolean superAdmin, boolean mfaRecent,
                             UUID institutionId) {
    }

    private static final class SetFormats {
        private SetFormats() {
        }

        private static boolean supported(String value) {
            return "JSON".equals(value) || "CSV".equals(value);
        }
    }

    private static final class SetOperations {
        private SetOperations() {
        }

        private static boolean allowed(String operation) {
            return Set.of("privacy-notices", "privacy-policies", "privacy-retention-policies", "privacy-holds",
                    "privacy-transfers", "privacy-processing-activities", "privacy-dpias", "privacy-breaches",
                    "privacy-data-inventory", "privacy-consent-records").contains(operation);
        }
    }
}
