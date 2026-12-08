package com.subhrodip.placementportal.audit.privacy

import io.micronaut.serde.annotation.Serdeable
import java.time.Instant
import java.util.UUID

object PrivacyDtos {
    @Serdeable @JvmRecord data class RequestCommand(val institutionId: UUID?, val verificationId: UUID?, val type: String?) { constructor(institutionId: UUID?, verificationId: UUID?) : this(institutionId, verificationId, null) }
    @Serdeable @JvmRecord data class VerificationCommand(val institutionId: UUID?, val challengeId: UUID?)
    @Serdeable @JvmRecord data class VerificationView(val verificationId: UUID, val institutionId: UUID, val status: String, val expiresAt: Instant)
    @Serdeable @JvmRecord data class ConsentWithdrawalCommand(val institutionId: UUID?, val consentId: UUID?, val purpose: String?)
    @Serdeable @JvmRecord data class AdminCommand(val institutionId: UUID?)
    @Serdeable @JvmRecord data class ExportCommand(val institutionId: UUID?, val format: String?)
    @Serdeable @JvmRecord data class GovernanceCommand(val institutionId: UUID?, val record: Any?)
    @Serdeable @JvmRecord data class RequestView(val requestId: UUID, val idempotencyKey: String, val type: String, val institutionId: UUID, val subjectRef: String, val verification: String, val status: String, val createdAt: Instant, val completedAt: Instant?)
    @Serdeable @JvmRecord data class ArtifactView(val artifactId: UUID, val requestId: UUID, val format: String, val expiresAt: Instant, val downloadCapability: String, val institutionId: UUID)
    @Serdeable @JvmRecord data class Outcome(val operationId: UUID, val institutionId: UUID, val status: String, val correlationId: UUID, val recordedAt: Instant)
}
