package com.subhrodip.placementportal.document;

import io.micronaut.core.annotation.Introspected;

import java.util.UUID;

@Introspected
public record DocumentUploadCommand(
        UUID institutionId,
        String ownerReference,
        String filename,
        String contentType,
        String checksumSha256,
        byte[] content) {
}
