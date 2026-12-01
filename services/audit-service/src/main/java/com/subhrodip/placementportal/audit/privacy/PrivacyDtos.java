package com.subhrodip.placementportal.audit.privacy;

import java.time.Instant;
import java.util.UUID;

final class PrivacyDtos {
    private PrivacyDtos() {
    }

    record RequestCommand(UUID institutionId, UUID verificationId, String type) {
        RequestCommand(UUID institutionId, UUID verificationId) {
            this(institutionId, verificationId, null);
        }
    }

    record VerificationCommand(UUID institutionId, UUID challengeId) {
    }

    record VerificationView(UUID verificationId, UUID institutionId, String status, Instant expiresAt) {
    }

    record ConsentWithdrawalCommand(UUID institutionId, UUID consentId, String purpose) {
    }

    record AdminCommand(UUID institutionId) {
    }

    record ExportCommand(UUID institutionId, String format) {
    }

    record GovernanceCommand(UUID institutionId, Object record) {
    }

    record RequestView(UUID requestId, String idempotencyKey, String type, UUID institutionId,
                       String subjectRef, String verification, String status, Instant createdAt,
                       Instant completedAt) {
    }

    record ArtifactView(UUID artifactId, UUID requestId, String format, Instant expiresAt,
                        String downloadCapability, UUID institutionId) {
    }

    record Outcome(UUID operationId, UUID institutionId, String status, UUID correlationId,
                   Instant recordedAt) {
    }
}
