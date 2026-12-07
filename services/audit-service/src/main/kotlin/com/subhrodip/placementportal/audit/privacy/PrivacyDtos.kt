package com.subhrodip.placementportal.audit.privacy

import java.time.Instant
import java.util.UUID

object PrivacyDtos {
    @JvmRecord data class RequestCommand(val institutionId: UUID?, val verificationId: UUID?, val type: String?) { constructor(institutionId: UUID?, verificationId: UUID?) : this(institutionId, verificationId, null) }
    @JvmRecord data class VerificationCommand(val institutionId: UUID?, val challengeId: UUID?)
    @JvmRecord data class VerificationView(val verificationId: UUID, val institutionId: UUID, val status: String, val expiresAt: Instant)
    @JvmRecord data class ConsentWithdrawalCommand(val institutionId: UUID?, val consentId: UUID?, val purpose: String?)
    @JvmRecord data class AdminCommand(val institutionId: UUID?)
    @JvmRecord data class ExportCommand(val institutionId: UUID?, val format: String?)
    @JvmRecord data class GovernanceCommand(val institutionId: UUID?, val record: Any?)
    @JvmRecord data class RequestView(val requestId: UUID, val idempotencyKey: String, val type: String, val institutionId: UUID, val subjectRef: String, val verification: String, val status: String, val createdAt: Instant, val completedAt: Instant?)
    @JvmRecord data class ArtifactView(val artifactId: UUID, val requestId: UUID, val format: String, val expiresAt: Instant, val downloadCapability: String, val institutionId: UUID)
    @JvmRecord data class Outcome(val operationId: UUID, val institutionId: UUID, val status: String, val correlationId: UUID, val recordedAt: Instant)
}
