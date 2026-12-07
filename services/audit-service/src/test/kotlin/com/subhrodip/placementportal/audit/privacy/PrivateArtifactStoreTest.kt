package com.subhrodip.placementportal.audit.privacy

import io.micronaut.http.HttpStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.UUID

internal class PrivateArtifactStoreTest {
    @Test
    fun unavailableStoreFailsClosed() {
        val store = UnavailablePrivateArtifactStore()
        val put = assertThrows(PrivacyRuntimeException::class.java) {
            store.put(UUID.randomUUID(), byteArrayOf(1), "JSON")
        }
        val get = assertThrows(PrivacyRuntimeException::class.java) {
            store.get(UUID.randomUUID(), "JSON")
        }
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, put.status())
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, get.status())
    }

    @Test
    fun s3StoreMapsStorageFailureToDependencyUnavailable() {
        val store = S3PrivateArtifactStore(
            "http://127.0.0.1:1",
            "us-east-1",
            "access",
            "secret",
            "private",
        )
        try {
            val exception = assertThrows(PrivacyRuntimeException::class.java) {
                store.put(UUID.randomUUID(), byteArrayOf(1), "JSON")
            }
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.status())
            assertThrows(PrivacyRuntimeException::class.java) {
                store.put(UUID.randomUUID(), byteArrayOf(1), "CSV")
            }
            assertThrows(PrivacyRuntimeException::class.java) {
                store.get(UUID.randomUUID(), "JSON")
            }
            assertThrows(PrivacyRuntimeException::class.java) {
                store.delete(UUID.randomUUID(), "CSV")
            }
        } finally {
            store.close()
        }
    }
}
