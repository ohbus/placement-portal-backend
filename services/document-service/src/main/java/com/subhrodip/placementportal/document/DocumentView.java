package com.subhrodip.placementportal.document;

import java.time.Instant;
import java.util.UUID;

public record DocumentView(
        UUID documentId,
        UUID institutionId,
        String ownerReference,
        String filename,
        String contentType,
        String checksumSha256,
        DocumentState state,
        Instant expiresAt) {
}
