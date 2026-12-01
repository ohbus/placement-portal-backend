package com.subhrodip.placementportal.document;

import java.time.Duration;
import java.util.UUID;

public interface ObjectStore {
    void put(String objectKey, byte[] content, String contentType);

    void delete(String objectKey);

    DownloadCapability issueDownload(UUID documentId, String objectKey, Duration lifetime);
}
