package com.subhrodip.placementportal.audit.privacy

import io.micronaut.http.HttpStatus
import java.util.UUID

internal class UnavailablePrivateArtifactStore : PrivateArtifactStore {
    override fun put(artifactId: UUID, content: ByteArray, format: String): Unit = throw unavailable()
    override fun get(artifactId: UUID, format: String): ByteArray = throw unavailable()
    override fun delete(artifactId: UUID, format: String): Unit = throw unavailable()

    private fun unavailable() = PrivacyRuntimeException(
        HttpStatus.SERVICE_UNAVAILABLE,
        "PRIVACY_STORAGE_UNAVAILABLE",
        "private artifact storage unavailable",
    )
}
