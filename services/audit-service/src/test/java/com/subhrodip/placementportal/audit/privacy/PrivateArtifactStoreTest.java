package com.subhrodip.placementportal.audit.privacy;

import io.micronaut.http.HttpStatus;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class PrivateArtifactStoreTest {
    @Test
    void unavailableStoreFailsClosed() {
        UnavailablePrivateArtifactStore store = new UnavailablePrivateArtifactStore();
        PrivacyRuntimeException put = assertThrows(PrivacyRuntimeException.class,
                () -> store.put(UUID.randomUUID(), new byte[] {1}, "JSON"));
        PrivacyRuntimeException get = assertThrows(PrivacyRuntimeException.class,
                () -> store.get(UUID.randomUUID(), "JSON"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, put.status());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, get.status());
    }

    @Test
    void s3StoreMapsStorageFailureToDependencyUnavailable() {
        S3PrivateArtifactStore store = new S3PrivateArtifactStore(
                "http://127.0.0.1:1", "us-east-1", "access", "secret", "private");
        try {
            PrivacyRuntimeException exception = assertThrows(PrivacyRuntimeException.class,
                    () -> store.put(UUID.randomUUID(), new byte[] {1}, "JSON"));
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.status());
            assertThrows(PrivacyRuntimeException.class,
                    () -> store.put(UUID.randomUUID(), new byte[] {1}, "CSV"));
            assertThrows(PrivacyRuntimeException.class,
                    () -> store.get(UUID.randomUUID(), "JSON"));
            assertThrows(PrivacyRuntimeException.class,
                    () -> store.delete(UUID.randomUUID(), "CSV"));
        } finally {
            store.close();
        }
    }
}
