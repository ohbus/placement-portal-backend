package com.subhrodip.placementportal.audit.privacy

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.annotation.Value
import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Inject
import jakarta.inject.Singleton
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.UUID
import javax.sql.DataSource

@Singleton
class PrivacyRuntimeService internal constructor(
    private val dataSource: DataSource,
    private val clock: Clock,
    mfaAssuranceSource: String?,
    private val artifactStore: PrivateArtifactStore,
) {
    private val mfaAssuranceSource: String = mfaAssuranceSource ?: ""

    @Inject
    constructor(
        dataSource: DataSource,
        @Value("\${placementportal.security.mfa-assurance-source:}") mfaAssuranceSource: String?,
        artifactStore: PrivateArtifactStore,
    ) : this(dataSource, Clock.systemUTC(), mfaAssuranceSource, artifactStore)

    internal constructor(
        dataSource: DataSource,
        clock: Clock,
        mfaAssuranceSource: String?,
    ) : this(dataSource, clock, mfaAssuranceSource, UnavailablePrivateArtifactStore())

    fun verify(
        command: PrivacyDtos.VerificationCommand?,
        idempotencyKey: String?,
        authentication: Authentication?,
        correlationId: UUID,
    ): PrivacyDtos.VerificationView {
        val principal = principal(authentication)
        if (command == null || command.institutionId == null || command.challengeId == null ||
            idempotencyKey == null || idempotencyKey.length !in 8..128
        ) {
            throw invalid("privacy verification is incomplete")
        }
        requireSelfService(authentication, command.institutionId)
        val verifiedClaim = authentication!!.attributes["privacy_subject_verified"]
        val challengeClaim = authentication.attributes["privacy_challenge_id"]
        val expiryClaim = authentication.attributes["privacy_verification_expires_at"]
        val proofExpiry = parseInstant(expiryClaim)
        if (!"true".equals(verifiedClaim?.toString(), ignoreCase = true) ||
            challengeClaim == null || command.challengeId.toString() != challengeClaim.toString() ||
            proofExpiry == null || !proofExpiry.isAfter(clock.instant())
        ) {
            throw PrivacyRuntimeException(
                HttpStatus.FORBIDDEN,
                "PRIVACY_VERIFICATION_REQUIRED",
                "verified subject authority is required",
            )
        }
        val now = clock.instant()
        val expiresAt = now.plus(Duration.ofMinutes(15))
        val operation = "privacy.verify-subject"
        val intentHash = digest("${command.institutionId}|${principal.issuer}|${principal.subject}|${command.challengeId}")
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                val existing = existingIdempotency(connection, operation, command.institutionId, idempotencyKey, intentHash)
                if (existing != null) {
                    connection.rollback()
                    return findVerification(connection, existing)
                }
                var verificationId = UUID.randomUUID()
                val inserted = connection.prepareStatement(
                    """
                    insert into privacy_verifications(verification_id, institution_id, issuer, subject_ref,
                      challenge_id, status, expires_at, created_at)
                    values (?, ?, ?, ?, ?, 'VERIFIED', ?, ?)
                    on conflict (institution_id, issuer, subject_ref, challenge_id) do nothing
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, verificationId)
                    statement.setObject(2, command.institutionId)
                    statement.setString(3, principal.issuer)
                    statement.setString(4, principal.subject)
                    statement.setObject(5, command.challengeId)
                    statement.setTimestamp(6, Timestamp.from(expiresAt))
                    statement.setTimestamp(7, Timestamp.from(now))
                    statement.executeUpdate()
                }
                if (inserted == 0) {
                    verificationId = findVerificationByChallenge(connection, command.institutionId, principal, command.challengeId)
                }
                claimIdempotency(connection, operation, command.institutionId, idempotencyKey, intentHash, verificationId)
                if (inserted != 0) {
                    recordAudit(
                        connection,
                        "privacy-verification",
                        command.institutionId,
                        principal.subject,
                        principal,
                        "SUCCESS",
                        null,
                        correlationId,
                    )
                }
                connection.commit()
                return if (inserted == 0) {
                    findVerification(connection, verificationId)
                } else {
                    PrivacyDtos.VerificationView(verificationId, command.institutionId, "VERIFIED", expiresAt)
                }
            }
        } catch (exception: SQLException) {
            throw unavailable(exception)
        }
    }

    fun submit(
        type: PrivacyOperations.RequestType?,
        command: PrivacyDtos.RequestCommand?,
        idempotencyKey: String?,
        authentication: Authentication?,
        correlationId: UUID,
    ): PrivacyDtos.RequestView {
        requireSelfService(authentication, command?.institutionId)
        val validCommand = command!!
        val institutionId = validCommand.institutionId!!
        if (type == null || validCommand.verificationId == null ||
            idempotencyKey == null || idempotencyKey.length !in 8..128
        ) {
            throw invalid("privacy request is incomplete")
        }
        if (validCommand.type != null && type.name != validCommand.type) {
            throw invalid("privacy request type does not match route")
        }
        val principal = principal(authentication)
        val now = clock.instant()
        val subject = principal.subject
        val hash = digest("${type.name}|$institutionId|$subject|${validCommand.verificationId}")
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                ensurePolicy(connection, institutionId)
                ensureVerification(connection, institutionId, principal, validCommand.verificationId)
                if (type == PrivacyOperations.RequestType.ERASURE) {
                    ensureNoActiveHold(connection, institutionId, subject)
                }
                var response = findByKey(connection, "privacy.request.${type.name}", "SELF_SERVICE", institutionId, idempotencyKey)
                if (response != null) {
                    if (hash != existingIntentHash(connection, response.requestId)) {
                        throw conflict("idempotency key was reused with different intent")
                    }
                    connection.rollback()
                    return response
                }
                val requestId = UUID.randomUUID()
                val inserted = connection.prepareStatement(
                    """
                    insert into privacy_requests(request_id, operation, principal_scope, institution_id,
                      idempotency_key, intent_hash, type, verification_id, subject_ref, verification, status, created_at)
                    values (?, ?, 'SELF_SERVICE', ?, ?, ?, ?, ?, ?, 'SUBJECT_VERIFIED', 'PENDING_APPROVAL', ?)
                    on conflict (operation, principal_scope, institution_id, idempotency_key) do nothing
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, requestId)
                    statement.setString(2, "privacy.request.${type.name}")
                    statement.setObject(3, institutionId)
                    statement.setString(4, idempotencyKey)
                    statement.setString(5, hash)
                    statement.setString(6, type.name)
                    statement.setObject(7, validCommand.verificationId)
                    statement.setString(8, subject)
                    statement.setTimestamp(9, Timestamp.from(now))
                    statement.executeUpdate()
                }
                if (inserted == 0) {
                    response = findByKey(connection, "privacy.request.${type.name}", "SELF_SERVICE", institutionId, idempotencyKey)
                    if (response == null || hash != existingIntentHash(connection, response.requestId)) {
                        throw conflict("idempotency key was reused with different intent")
                    }
                    connection.rollback()
                    return response
                }
                recordAudit(connection, "privacy-request", institutionId, subject, principal, "SUCCESS", null, correlationId)
                val created = find(connection, requestId)!!
                connection.commit()
                return created
            }
        } catch (exception: SQLException) {
            throw unavailable(exception)
        }
    }

    fun status(requestId: UUID, authentication: Authentication?, correlationId: UUID): PrivacyDtos.RequestView {
        val principal = principal(authentication)
        try {
            dataSource.connection.use { connection ->
                val view = find(connection, requestId)
                if (view == null || !sameSubjectOrAdmin(principal, view)) {
                    throw notFound()
                }
                recordAudit(connection, "privacy-status", view.institutionId, view.subjectRef, principal, "SUCCESS", null, correlationId)
                return view
            }
        } catch (exception: SQLException) {
            throw unavailable(exception)
        }
    }

    fun withdrawConsent(
        command: PrivacyDtos.ConsentWithdrawalCommand?,
        authentication: Authentication?,
        idempotencyKey: String?,
        correlationId: UUID,
    ): PrivacyDtos.Outcome {
        val principal = principal(authentication)
        if (command == null || command.institutionId == null || command.consentId == null ||
            command.purpose.isNullOrBlank() || idempotencyKey == null || idempotencyKey.length !in 8..128
        ) {
            throw invalid("consent withdrawal is incomplete")
        }
        requireSelfService(authentication, command.institutionId)
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                ensurePolicy(connection, command.institutionId)
                if (!hasActiveVerification(connection, command.institutionId, principal)) {
                    throw PrivacyRuntimeException(
                        HttpStatus.FORBIDDEN,
                        "PRIVACY_VERIFICATION_REQUIRED",
                        "verified subject authority is required",
                    )
                }
                val operationId = UUID.randomUUID()
                val duplicate = claimIdempotency(
                    connection,
                    "privacy.consent.withdraw",
                    command.institutionId,
                    idempotencyKey,
                    digest("${command.institutionId}|${command.consentId}|${command.purpose}|${principal.subject}"),
                    operationId,
                )
                if (duplicate != null) {
                    connection.rollback()
                    return PrivacyDtos.Outcome(duplicate, command.institutionId, "DUPLICATE", correlationId, clock.instant())
                }
                connection.prepareStatement(
                    """
                    update privacy_consents set status = 'WITHDRAWN'
                    where consent_id = ? and institution_id = ? and subject_ref = ? and purpose = ?
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, command.consentId)
                    statement.setObject(2, command.institutionId)
                    statement.setString(3, principal.subject)
                    statement.setString(4, command.purpose)
                    if (statement.executeUpdate() != 1) {
                        throw notFound()
                    }
                }
                recordAudit(
                    connection,
                    "privacy-consent-withdrawal",
                    command.institutionId,
                    principal.subject,
                    principal,
                    "SUCCESS",
                    null,
                    correlationId,
                )
                val response = PrivacyDtos.Outcome(operationId, command.institutionId, "COMPLETED", correlationId, clock.instant())
                connection.commit()
                return response
            }
        } catch (exception: SQLException) {
            throw unavailable(exception)
        }
    }

    fun decide(
        requestId: UUID,
        approve: Boolean,
        command: PrivacyDtos.AdminCommand?,
        authentication: Authentication?,
        reason: String?,
        correlationId: UUID,
        idempotencyKey: String?,
    ): PrivacyDtos.RequestView {
        val principal = requireAdmin(authentication, reason, command?.institutionId)
        val institutionId = command!!.institutionId!!
        if (idempotencyKey == null || idempotencyKey.length !in 8..128) {
            throw invalid("idempotency key is required")
        }
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                val view = find(connection, requestId)
                if (view == null || view.institutionId != institutionId) {
                    throw notFound()
                }
                val status = if (approve) "APPROVED" else "REJECTED"
                val operation = if (approve) "privacy.request.approve" else "privacy.request.reject"
                if (approve && PrivacyOperations.RequestType.ERASURE.name == view.type) {
                    ensureNoActiveHold(connection, institutionId, view.subjectRef)
                }
                val duplicate = claimIdempotency(
                    connection,
                    operation,
                    institutionId,
                    idempotencyKey,
                    digest("$requestId|$institutionId|$status"),
                    requestId,
                )
                if (duplicate != null) {
                    connection.rollback()
                    return find(connection, requestId)!!
                }
                connection.prepareStatement(
                    "update privacy_requests set status = ?, completed_at = case when ? = 'REJECTED' then ? else completed_at end where request_id = ? and status = 'PENDING_APPROVAL'",
                ).use { statement ->
                    statement.setString(1, status)
                    statement.setString(2, status)
                    statement.setTimestamp(3, Timestamp.from(clock.instant()))
                    statement.setObject(4, requestId)
                    if (statement.executeUpdate() != 1) {
                        throw conflict("privacy request is no longer pending")
                    }
                }
                if (approve && PrivacyOperations.RequestType.ERASURE.name == view.type) {
                    insertTombstone(connection, requestId, institutionId, view.subjectRef)
                }
                recordAudit(
                    connection,
                    if (approve) "privacy-approval" else "privacy-rejection",
                    view.institutionId,
                    view.subjectRef,
                    principal,
                    "SUCCESS",
                    reason,
                    correlationId,
                )
                val response = find(connection, requestId)!!
                connection.commit()
                return response
            }
        } catch (exception: SQLException) {
            throw unavailable(exception)
        }
    }

    fun export(
        requestId: UUID,
        command: PrivacyDtos.ExportCommand?,
        authentication: Authentication?,
        reason: String?,
        idempotencyKey: String?,
        correlationId: UUID,
    ): PrivacyDtos.ArtifactView {
        val principal = requireAdmin(authentication, reason, command?.institutionId)
        val validCommand = command!!
        val institutionId = validCommand.institutionId!!
        val format = validCommand.format
        if (format == null || !SetFormats.supported(format) || idempotencyKey == null || idempotencyKey.length !in 8..128) {
            throw invalid("export command is incomplete")
        }
        var storedArtifact: Pair<UUID, String>? = null
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                val request = find(connection, requestId)
                if (request == null || request.institutionId != institutionId ||
                    ("APPROVED" != request.status && "IN_PROGRESS" != request.status)
                ) {
                    throw notFound()
                }
                val existing = artifactByRequest(connection, requestId)
                if (existing != null) {
                    connection.rollback()
                    return existing
                }
                val artifactId = UUID.randomUUID()
                val expiresAt = clock.instant().plus(Duration.ofMinutes(15))
                val capability = UUID.randomUUID().toString() + UUID.randomUUID().toString()
                val duplicate = claimIdempotency(
                    connection,
                    "privacy.request.export",
                    institutionId,
                    idempotencyKey,
                    digest("$requestId|$institutionId|$format"),
                    artifactId,
                )
                if (duplicate != null) {
                    connection.rollback()
                    return artifactByRequest(connection, requestId)
                        ?: throw conflict("export artifact is unavailable")
                }
                connection.prepareStatement(
                    """
                    insert into privacy_artifacts(artifact_id, request_id, institution_id, format, expires_at, download_capability)
                    values (?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, artifactId)
                    statement.setObject(2, requestId)
                    statement.setObject(3, institutionId)
                    statement.setString(4, format)
                    statement.setTimestamp(5, Timestamp.from(expiresAt))
                    statement.setString(6, capability)
                    statement.executeUpdate()
                }
                val content = exportContent(request, artifactId, expiresAt, format)
                storedArtifact = artifactId to format
                artifactStore.put(artifactId, content, format)
                recordAudit(
                    connection,
                    "privacy-export",
                    request.institutionId,
                    request.subjectRef,
                    principal,
                    "SUCCESS",
                    reason,
                    correlationId,
                )
                val response = PrivacyDtos.ArtifactView(artifactId, requestId, format, expiresAt, capability, institutionId)
                connection.commit()
                return response
            }
        } catch (exception: SQLException) {
            cleanupStoredArtifact(storedArtifact)
            throw unavailable(exception)
        } catch (exception: PrivacyRuntimeException) {
            cleanupStoredArtifact(storedArtifact)
            throw exception
        }
    }

    private fun cleanupStoredArtifact(storedArtifact: Pair<UUID, String>?) {
        if (storedArtifact == null) {
            return
        }
        try {
            artifactStore.delete(storedArtifact.first, storedArtifact.second)
        } catch (_: PrivacyRuntimeException) {
            // The original failure remains fail-closed; reconciliation can retry cleanup.
        }
    }

    fun download(
        requestId: UUID,
        artifactId: UUID,
        capability: String?,
        authentication: Authentication?,
        correlationId: UUID,
    ): ByteArray {
        val principal = principal(authentication)
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    """
                    select a.institution_id, a.download_capability, a.expires_at, a.format, r.subject_ref
                    from privacy_artifacts a join privacy_requests r on r.request_id = a.request_id
                    where a.artifact_id = ? and a.request_id = ?
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, artifactId)
                    statement.setObject(2, requestId)
                    statement.executeQuery().use { result ->
                        if (!result.next()) throw notFound()
                        val institutionId = result.getObject("institution_id") as UUID
                        val expiresAt = result.getTimestamp("expires_at").toInstant()
                        val subjectRef = result.getString("subject_ref")
                        val format = result.getString("format")
                        if (!constantTime(capability, result.getString("download_capability")) ||
                            !expiresAt.isAfter(clock.instant()) ||
                            (principal.subject != subjectRef && !(principal.superAdmin && principal.mfaRecent)) ||
                            !institutionMatches(principal, institutionId)
                        ) {
                            throw PrivacyRuntimeException(HttpStatus.GONE, "PRIVACY_ARTIFACT_EXPIRED", "artifact is unavailable")
                        }
                        val content = artifactStore.get(artifactId, format)
                        connection.prepareStatement(
                            "update privacy_artifacts set downloaded_at = ? where artifact_id = ?",
                        ).use { update ->
                            update.setTimestamp(1, Timestamp.from(clock.instant()))
                            update.setObject(2, artifactId)
                            update.executeUpdate()
                        }
                        recordAudit(
                            connection,
                            "privacy-export-download",
                            institutionId,
                            subjectRef,
                            principal,
                            "SUCCESS",
                            null,
                            correlationId,
                        )
                        return content
                    }
                }
            }
        } catch (exception: SQLException) {
            throw unavailable(exception)
        }
    }

    fun governance(
        operation: String,
        command: PrivacyDtos.GovernanceCommand?,
        authentication: Authentication?,
        reason: String?,
        idempotencyKey: String?,
        correlationId: UUID,
    ): PrivacyDtos.Outcome {
        val principal = requireAdmin(authentication, reason, command?.institutionId)
        val validCommand = command!!
        val institutionId = validCommand.institutionId!!
        if (idempotencyKey == null || idempotencyKey.length !in 8..128) {
            throw invalid("governance command is incomplete")
        }
        if (!SetOperations.allowed(operation)) {
            throw invalid("unsupported governance operation")
        }
        val record = validCommand.record ?: throw invalid("governance record is required")
        ensureRecordInstitutionScope(institutionId, record)
        val recordJson = try {
            JSON.writeValueAsString(record)
        } catch (_: JsonProcessingException) {
            throw invalid("governance record is not serializable")
        }
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                val operationId = UUID.randomUUID()
                val duplicate = claimIdempotency(
                    connection,
                    "privacy.admin.$operation",
                    institutionId,
                    idempotencyKey,
                    digest("$operation|$institutionId|$record"),
                    operationId,
                )
                if (duplicate != null) {
                    connection.rollback()
                    return PrivacyDtos.Outcome(duplicate, institutionId, "DUPLICATE", correlationId, clock.instant())
                }
                if ("privacy-holds" == operation) {
                    recordHold(connection, institutionId, record, principal)
                } else if ("privacy-policies" == operation) {
                    recordPolicy(connection, institutionId, record)
                }
                connection.prepareStatement(
                    """
                    insert into privacy_governance_records(operation_id, operation, institution_id, record_json,
                      actor_subject_hash, reason_hash, recorded_at)
                    values (?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                ).use { statement ->
                    statement.setObject(1, operationId)
                    statement.setString(2, operation)
                    statement.setObject(3, institutionId)
                    statement.setString(4, recordJson)
                    statement.setString(5, digest(principal.subject))
                    statement.setString(6, digest(reason!!))
                    statement.setTimestamp(7, Timestamp.from(clock.instant()))
                    statement.executeUpdate()
                }
                recordAudit(connection, operation, institutionId, null, principal, "SUCCESS", reason, correlationId)
                val response = PrivacyDtos.Outcome(operationId, institutionId, "COMPLETED", correlationId, clock.instant())
                connection.commit()
                return response
            }
        } catch (exception: SQLException) {
            throw unavailable(exception)
        }
    }

    private fun ensurePolicy(connection: Connection, institutionId: UUID) {
        connection.prepareStatement("select 1 from privacy_policies where institution_id = ? and active limit 1").use { statement ->
            statement.setObject(1, institutionId)
            statement.executeQuery().use { result ->
                if (!result.next()) {
                    throw PrivacyRuntimeException(HttpStatus.FORBIDDEN, "PRIVACY_POLICY_MISSING", "active privacy policy is required")
                }
            }
        }
    }

    private fun exportContent(
        request: PrivacyDtos.RequestView,
        artifactId: UUID,
        expiresAt: Instant,
        format: String,
    ): ByteArray {
        val subject = jsonEscape(request.subjectRef)
        val requestId = request.requestId.toString()
        if ("CSV" == format) {
            return (
                "requestId,institutionId,subjectRef,type,status,artifactId,expiresAt\n" +
                    "$requestId,${request.institutionId},${csvEscape(request.subjectRef)}," +
                    "${request.type},${request.status},$artifactId,$expiresAt\n"
                ).toByteArray(StandardCharsets.UTF_8)
        }
        return (
            "{\"requestId\":\"$requestId\",\"institutionId\":\"${request.institutionId}\"," +
                "\"subjectRef\":\"$subject\",\"type\":\"${request.type}\",\"status\":\"${request.status}\"," +
                "\"artifactId\":\"$artifactId\",\"expiresAt\":\"$expiresAt\"}"
            ).toByteArray(StandardCharsets.UTF_8)
    }

    private fun ensureVerification(
        connection: Connection,
        institutionId: UUID,
        principal: Principal,
        verificationId: UUID,
    ) {
        connection.prepareStatement(
            """
            select 1 from privacy_verifications
            where verification_id = ? and institution_id = ? and issuer = ? and subject_ref = ?
              and status = 'VERIFIED' and expires_at > ?
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, verificationId)
            statement.setObject(2, institutionId)
            statement.setString(3, principal.issuer)
            statement.setString(4, principal.subject)
            statement.setTimestamp(5, Timestamp.from(clock.instant()))
            statement.executeQuery().use { result ->
                if (!result.next()) {
                    throw PrivacyRuntimeException(
                        HttpStatus.FORBIDDEN,
                        "PRIVACY_VERIFICATION_REQUIRED",
                        "verified subject authority is required",
                    )
                }
            }
        }
    }

    private fun hasActiveVerification(connection: Connection, institutionId: UUID, principal: Principal): Boolean {
        connection.prepareStatement(
            """
            select 1 from privacy_verifications
            where institution_id = ? and issuer = ? and subject_ref = ?
              and status = 'VERIFIED' and expires_at > ?
            limit 1
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, institutionId)
            statement.setString(2, principal.issuer)
            statement.setString(3, principal.subject)
            statement.setTimestamp(4, Timestamp.from(clock.instant()))
            statement.executeQuery().use { result ->
                return result.next()
            }
        }
    }

    private fun ensureNoActiveHold(connection: Connection, institutionId: UUID, subjectRef: String) {
        connection.prepareStatement(
            "select 1 from privacy_holds where institution_id = ? and subject_ref = ? and status = 'ACTIVE' limit 1",
        ).use { statement ->
            statement.setObject(1, institutionId)
            statement.setString(2, subjectRef)
            statement.executeQuery().use { result ->
                if (result.next()) {
                    throw PrivacyRuntimeException(HttpStatus.CONFLICT, "PRIVACY_LEGAL_HOLD", "legal hold blocks erasure")
                }
            }
        }
    }

    private fun insertTombstone(connection: Connection, requestId: UUID, institutionId: UUID, subjectRef: String) {
        connection.prepareStatement(
            "insert into privacy_tombstones(tombstone_id, institution_id, subject_ref_hash, request_id, created_at) values (?, ?, ?, ?, ?)",
        ).use { statement ->
            statement.setObject(1, UUID.randomUUID())
            statement.setObject(2, institutionId)
            statement.setString(3, digest(subjectRef))
            statement.setObject(4, requestId)
            statement.setTimestamp(5, Timestamp.from(clock.instant()))
            statement.executeUpdate()
        }
    }

    private fun recordHold(connection: Connection, institutionId: UUID, value: Any, principal: Principal) {
        ensureRecordInstitutionScope(institutionId, value)
        if (value !is Map<*, *>) {
            throw invalid("legal hold record is required")
        }
        val subjectRef = text(value["subjectRef"])
        val holdReason = text(value["reason"])
        if (subjectRef == null || holdReason == null || subjectRef.length > 128 || holdReason.length > 500) {
            throw invalid("legal hold record is incomplete")
        }
        connection.prepareStatement(
            "insert into privacy_holds(hold_id, institution_id, subject_ref, reason, status, applied_by, applied_at) values (?, ?, ?, ?, 'ACTIVE', ?, ?)",
        ).use { statement ->
            statement.setObject(1, UUID.randomUUID())
            statement.setObject(2, institutionId)
            statement.setString(3, subjectRef)
            statement.setString(4, holdReason)
            statement.setString(5, principal.subject)
            statement.setTimestamp(6, Timestamp.from(clock.instant()))
            statement.executeUpdate()
        }
    }

    private fun recordPolicy(connection: Connection, institutionId: UUID, value: Any) {
        if (value !is Map<*, *>) {
            throw invalid("privacy policy record is required")
        }
        val policyId = text(value["policyId"])
        val purpose = text(value["purpose"])
        val noticeVersion = text(value["noticeVersion"])
        val retentionClass = text(value["retentionClass"])
        val legalBases = value["legalBases"]
        val consentRequired = value["consentRequired"]
        val active = value["active"]
        if (policyId == null || purpose == null || noticeVersion == null || retentionClass == null ||
            legalBases !is Collection<*> || legalBases.isEmpty() ||
            consentRequired !is Boolean || active != true
        ) {
            throw invalid("privacy policy record is incomplete")
        }
        val legalBasis = legalBases.map { it.toString().trim() }.filter { it.isNotBlank() }
            .reduceOrNull { left, right -> "$left,$right" } ?: throw invalid("legal basis is required")
        connection.prepareStatement(
            """
            insert into privacy_policies(policy_id, institution_id, purpose, legal_basis, notice_version,
              retention_class, consent_required, active, recorded_at)
            values (?, ?, ?, ?, ?, ?, ?, true, ?)
            on conflict (institution_id, policy_id) do update set purpose = excluded.purpose,
              legal_basis = excluded.legal_basis, notice_version = excluded.notice_version,
              retention_class = excluded.retention_class, consent_required = excluded.consent_required,
              active = true, recorded_at = excluded.recorded_at
            """.trimIndent(),
        ).use { statement ->
            statement.setString(1, policyId)
            statement.setObject(2, institutionId)
            statement.setString(3, purpose)
            statement.setString(4, legalBasis)
            statement.setString(5, noticeVersion)
            statement.setString(6, retentionClass)
            statement.setBoolean(7, consentRequired)
            statement.setTimestamp(8, Timestamp.from(clock.instant()))
            statement.executeUpdate()
        }
    }

    private fun find(connection: Connection, requestId: UUID): PrivacyDtos.RequestView? {
        connection.prepareStatement(
            "select request_id, idempotency_key, type, institution_id, subject_ref, verification, status, created_at, completed_at from privacy_requests where request_id = ?",
        ).use { statement ->
            statement.setObject(1, requestId)
            statement.executeQuery().use { result ->
                return if (result.next()) view(result) else null
            }
        }
    }

    private fun findByKey(
        connection: Connection,
        operation: String,
        scope: String,
        institutionId: UUID,
        key: String,
    ): PrivacyDtos.RequestView? {
        connection.prepareStatement(
            "select request_id, idempotency_key, type, institution_id, subject_ref, verification, status, created_at, completed_at from privacy_requests where operation = ? and principal_scope = ? and institution_id = ? and idempotency_key = ?",
        ).use { statement ->
            statement.setString(1, operation)
            statement.setString(2, scope)
            statement.setObject(3, institutionId)
            statement.setString(4, key)
            statement.executeQuery().use { result ->
                return if (result.next()) view(result) else null
            }
        }
    }

    private fun existingIntentHash(connection: Connection, requestId: UUID): String {
        connection.prepareStatement("select intent_hash from privacy_requests where request_id = ?").use { statement ->
            statement.setObject(1, requestId)
            statement.executeQuery().use { result ->
                if (!result.next()) throw notFound()
                return result.getString(1)
            }
        }
    }

    private fun artifactByRequest(connection: Connection, requestId: UUID): PrivacyDtos.ArtifactView? {
        connection.prepareStatement(
            "select artifact_id, institution_id, format, expires_at, download_capability from privacy_artifacts where request_id = ?",
        ).use { statement ->
            statement.setObject(1, requestId)
            statement.executeQuery().use { result ->
                return if (result.next()) {
                    PrivacyDtos.ArtifactView(
                        result.getObject("artifact_id") as UUID,
                        requestId,
                        result.getString("format"),
                        result.getTimestamp("expires_at").toInstant(),
                        result.getString("download_capability"),
                        result.getObject("institution_id") as UUID,
                    )
                } else {
                    null
                }
            }
        }
    }

    private fun existingIdempotency(
        connection: Connection,
        operation: String,
        institutionId: UUID,
        key: String,
        intentHash: String,
    ): UUID? {
        var response: UUID? = null
        connection.prepareStatement(
            "select intent_hash, response_id from privacy_idempotency where operation = ? and principal_scope = 'INSTITUTION' and institution_id = ? and idempotency_key = ?",
        ).use { query ->
            query.setString(1, operation)
            query.setObject(2, institutionId)
            query.setString(3, key)
            query.executeQuery().use { result ->
                if (result.next()) {
                    if (intentHash != result.getString("intent_hash")) {
                        throw conflict("idempotency key was reused with different intent")
                    }
                    response = result.getObject("response_id") as UUID
                }
            }
        }
        return response
    }

    private fun findVerification(connection: Connection, verificationId: UUID): PrivacyDtos.VerificationView {
        connection.prepareStatement(
            "select verification_id, institution_id, status, expires_at from privacy_verifications where verification_id = ?",
        ).use { query ->
            query.setObject(1, verificationId)
            query.executeQuery().use { result ->
                if (!result.next()) {
                    throw notFound()
                }
                return PrivacyDtos.VerificationView(
                    result.getObject("verification_id") as UUID,
                    result.getObject("institution_id") as UUID,
                    result.getString("status"),
                    result.getTimestamp("expires_at").toInstant(),
                )
            }
        }
    }

    private fun findVerificationByChallenge(
        connection: Connection,
        institutionId: UUID,
        principal: Principal,
        challengeId: UUID,
    ): UUID {
        connection.prepareStatement(
            "select verification_id from privacy_verifications where institution_id = ? and issuer = ? and subject_ref = ? and challenge_id = ?",
        ).use { query ->
            query.setObject(1, institutionId)
            query.setString(2, principal.issuer)
            query.setString(3, principal.subject)
            query.setObject(4, challengeId)
            query.executeQuery().use { result ->
                if (!result.next()) {
                    throw unavailable(SQLException("verification disappeared after conflict"))
                }
                return result.getObject("verification_id") as UUID
            }
        }
    }

    private fun claimIdempotency(
        connection: Connection,
        operation: String,
        institutionId: UUID,
        key: String,
        intentHash: String,
        responseId: UUID,
    ): UUID? {
        val previous = existingIdempotency(connection, operation, institutionId, key, intentHash)
        if (previous != null) {
            return previous
        }
        val savepoint = connection.setSavepoint()
        try {
            connection.prepareStatement(
                "insert into privacy_idempotency(operation, principal_scope, institution_id, idempotency_key, intent_hash, response_id, created_at) values (?, 'INSTITUTION', ?, ?, ?, ?, ?)",
            ).use { insert ->
                insert.setString(1, operation)
                insert.setObject(2, institutionId)
                insert.setString(3, key)
                insert.setString(4, intentHash)
                insert.setObject(5, responseId)
                insert.setTimestamp(6, Timestamp.from(clock.instant()))
                insert.executeUpdate()
            }
        } catch (exception: SQLException) {
            if ("23505" != exception.sqlState) {
                throw exception
            }
            connection.rollback(savepoint)
            val existing = existingIdempotency(connection, operation, institutionId, key, intentHash)
            if (existing != null) {
                return existing
            }
            throw exception
        }
        return null
    }

    private fun recordAudit(
        connection: Connection,
        action: String,
        institutionId: UUID,
        subjectRef: String?,
        principal: Principal,
        outcome: String,
        reason: String?,
        correlationId: UUID,
    ) {
        connection.prepareStatement(
            """
            insert into privacy_audit(audit_id, action, institution_id, subject_ref_hash, actor_issuer,
              actor_subject_hash, outcome, reason_hash, correlation_id, occurred_at)
            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { statement ->
            statement.setObject(1, UUID.randomUUID())
            statement.setString(2, action)
            statement.setObject(3, institutionId)
            statement.setString(4, subjectRef?.let(::digest))
            statement.setString(5, principal.issuer)
            statement.setString(6, digest(principal.subject))
            statement.setString(7, outcome)
            statement.setString(8, reason?.let(::digest))
            statement.setObject(9, correlationId)
            statement.setTimestamp(10, Timestamp.from(clock.instant()))
            statement.executeUpdate()
        }
    }

    private fun principal(authentication: Authentication?): Principal {
        if (authentication == null || authentication.name.isNullOrBlank()) {
            throw PrivacyRuntimeException(HttpStatus.UNAUTHORIZED, "INVALID_TOKEN", "authenticated subject is required")
        }
        val issuerValue = authentication.attributes["iss"]
        if (issuerValue == null || issuerValue.toString().isBlank()) {
            throw PrivacyRuntimeException(HttpStatus.UNAUTHORIZED, "INVALID_TOKEN", "trusted issuer is required")
        }
        val admin = authentication.roles.any { it == "platform-super-admin" } ||
            roleClaim(authentication.attributes["realm_access"])
        val mfa = authentication.attributes["mfa_assurance"]
        val source = authentication.attributes["mfa_assurance_source"]
        val mfaRecent = mfaAssuranceSource.isNotBlank() &&
            "MFA_RECENT" == mfa?.toString() &&
            source != null && source.toString() == mfaAssuranceSource
        return Principal(
            issuerValue.toString(),
            authentication.name,
            admin,
            mfaRecent,
            institutionClaim(authentication.attributes["institution_id"]),
        )
    }

    private fun requireSelfService(authentication: Authentication?, institutionId: UUID?) {
        val principal = principal(authentication)
        if (institutionId == null || principal.institutionId == null || principal.institutionId != institutionId) {
            throw PrivacyRuntimeException(
                HttpStatus.FORBIDDEN,
                "PRIVACY_SCOPE_DENIED",
                "authenticated institution scope is required",
            )
        }
    }

    private fun requireAdmin(authentication: Authentication?, reason: String?, institutionId: UUID?): Principal {
        val principal = principal(authentication)
        if (!principal.superAdmin || !principal.mfaRecent ||
            reason.isNullOrBlank() || institutionId == null
        ) {
            throw PrivacyRuntimeException(
                HttpStatus.FORBIDDEN,
                "PRIVACY_AUTHORIZATION_DENIED",
                "privacy authorization denied",
            )
        }
        return principal
    }

    private fun sameSubjectOrAdmin(principal: Principal, view: PrivacyDtos.RequestView): Boolean =
        institutionMatches(principal, view.institutionId) &&
            (principal.subject == view.subjectRef || (principal.superAdmin && principal.mfaRecent))

    private data class Principal(
        val issuer: String,
        val subject: String,
        val superAdmin: Boolean,
        val mfaRecent: Boolean,
        val institutionId: UUID?,
    )

    private object SetFormats {
        fun supported(value: String): Boolean = "JSON" == value || "CSV" == value
    }

    private object SetOperations {
        private val ALLOWED = setOf(
            "privacy-notices",
            "privacy-policies",
            "privacy-retention-policies",
            "privacy-holds",
            "privacy-transfers",
            "privacy-processing-activities",
            "privacy-dpias",
            "privacy-breaches",
            "privacy-data-inventory",
            "privacy-consent-records",
        )

        fun allowed(operation: String): Boolean = operation in ALLOWED
    }

    companion object {
        private val JSON = ObjectMapper()

        private fun ensureRecordInstitutionScope(institutionId: UUID, value: Any) {
            if (value is Map<*, *>) {
                val recordInstitution = value["institutionId"]
                if (recordInstitution != null && institutionId.toString() != recordInstitution.toString()) {
                    throw PrivacyRuntimeException(
                        HttpStatus.FORBIDDEN,
                        "PRIVACY_SCOPE_DENIED",
                        "privacy record institution scope does not match command scope",
                    )
                }
            }
        }

        private fun csvEscape(value: String): String = "\"${value.replace("\"", "\"\"")}\""

        private fun jsonEscape(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

        private fun text(value: Any?): String? = value?.toString()?.trim()?.takeIf { it.isNotEmpty() }

        private fun view(result: ResultSet): PrivacyDtos.RequestView {
            val completed = result.getTimestamp("completed_at")
            return PrivacyDtos.RequestView(
                result.getObject("request_id") as UUID,
                result.getString("idempotency_key"),
                result.getString("type"),
                result.getObject("institution_id") as UUID,
                result.getString("subject_ref"),
                result.getString("verification"),
                result.getString("status"),
                result.getTimestamp("created_at").toInstant(),
                completed?.toInstant(),
            )
        }

        private fun institutionClaim(value: Any?): UUID? {
            if (value == null) return null
            return try {
                UUID.fromString(value.toString())
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun parseInstant(value: Any?): Instant? {
            if (value == null) return null
            return try {
                Instant.parse(value.toString())
            } catch (_: RuntimeException) {
                null
            }
        }

        private fun roleClaim(value: Any?): Boolean {
            if (value !is Map<*, *>) return false
            val roles = value["roles"] as? Collection<*> ?: return false
            return roles.any { it == "platform-super-admin" }
        }

        private fun constantTime(left: String?, right: String?): Boolean {
            if (left == null || right == null) return false
            return MessageDigest.isEqual(
                left.toByteArray(StandardCharsets.UTF_8),
                right.toByteArray(StandardCharsets.UTF_8),
            )
        }

        private fun digest(value: String): String =
            try {
                HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8)),
                )
            } catch (exception: NoSuchAlgorithmException) {
                throw IllegalStateException(exception)
            }

        private fun institutionMatches(principal: Principal, institutionId: UUID): Boolean =
            principal.institutionId != null && principal.institutionId == institutionId

        private fun invalid(message: String): PrivacyRuntimeException =
            PrivacyRuntimeException(HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_PRIVACY_REQUEST", message)

        private fun conflict(message: String): PrivacyRuntimeException =
            PrivacyRuntimeException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", message)

        private fun notFound(): PrivacyRuntimeException =
            PrivacyRuntimeException(HttpStatus.NOT_FOUND, "PRIVACY_NOT_FOUND", "privacy record is not available")

        private fun unavailable(exception: SQLException): PrivacyRuntimeException =
            PrivacyRuntimeException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "PRIVACY_DEPENDENCY_UNAVAILABLE",
                "privacy dependency unavailable",
            )
    }
}
