package com.subhrodip.placementportal.audit.privacy;

import java.util.UUID;

public interface PrivateArtifactStore {
    void put(UUID artifactId, byte[] content, String format);

    byte[] get(UUID artifactId, String format);

    void delete(UUID artifactId, String format);
}
