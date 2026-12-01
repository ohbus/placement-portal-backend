package com.subhrodip.placementportal.audit.privacy;

import io.micronaut.http.HttpStatus;

import java.util.UUID;

final class UnavailablePrivateArtifactStore implements PrivateArtifactStore {
    @Override
    public void put(UUID artifactId, byte[] content, String format) {
        throw unavailable();
    }

    @Override
    public byte[] get(UUID artifactId, String format) {
        throw unavailable();
    }

    @Override
    public void delete(UUID artifactId, String format) {
        throw unavailable();
    }

    private static PrivacyRuntimeException unavailable() {
        return new PrivacyRuntimeException(HttpStatus.SERVICE_UNAVAILABLE,
                "PRIVACY_STORAGE_UNAVAILABLE", "private artifact storage unavailable");
    }
}
