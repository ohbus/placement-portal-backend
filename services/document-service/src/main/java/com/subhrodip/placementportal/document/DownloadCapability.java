package com.subhrodip.placementportal.document;

import java.time.Instant;
import java.util.UUID;

public record DownloadCapability(UUID documentId, String url, Instant expiresAt) {
}
