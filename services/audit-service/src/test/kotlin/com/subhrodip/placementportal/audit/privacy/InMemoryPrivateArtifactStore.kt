package com.subhrodip.placementportal.audit.privacy

import io.micronaut.http.HttpStatus
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class InMemoryPrivateArtifactStore : PrivateArtifactStore {
    private val artifacts = ConcurrentHashMap<UUID, ByteArray>()

    override fun put(artifactId: UUID, content: ByteArray, format: String) {
        artifacts[artifactId] = content.clone()
    }

    override fun get(artifactId: UUID, format: String): ByteArray {
        val content = artifacts[artifactId]
            ?: throw PrivacyRuntimeException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "PRIVACY_STORAGE_UNAVAILABLE",
                "private artifact storage unavailable",
            )
        return content.clone()
    }

    override fun delete(artifactId: UUID, format: String) {
        artifacts.remove(artifactId)
    }

    fun contains(artifactId: UUID): Boolean = artifacts.containsKey(artifactId)

    fun size(): Int = artifacts.size
}
