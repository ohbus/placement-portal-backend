package com.subhrodip.placementportal.audit.privacy;

import io.micronaut.http.HttpStatus;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class InMemoryPrivateArtifactStore implements PrivateArtifactStore {
    private final Map<UUID, byte[]> artifacts = new ConcurrentHashMap<>();

    @Override
    public void put(UUID artifactId, byte[] content, String format) {
        artifacts.put(artifactId, content.clone());
    }

    @Override
    public byte[] get(UUID artifactId, String format) {
        byte[] content = artifacts.get(artifactId);
        if (content == null) {
            throw new PrivacyRuntimeException(HttpStatus.SERVICE_UNAVAILABLE,
                    "PRIVACY_STORAGE_UNAVAILABLE", "private artifact storage unavailable");
        }
        return content.clone();
    }

    @Override
    public void delete(UUID artifactId, String format) {
        artifacts.remove(artifactId);
    }

    boolean contains(UUID artifactId) {
        return artifacts.containsKey(artifactId);
    }

    int size() {
        return artifacts.size();
    }
}
