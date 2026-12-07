package com.subhrodip.placementportal.assessment;

import java.time.Instant;
import java.util.UUID;

public record TranscriptView(UUID transcriptId, UUID institutionId, UUID studentId,
                             UUID resultVersionId, String documentReference, Instant expiresAt) {
}
