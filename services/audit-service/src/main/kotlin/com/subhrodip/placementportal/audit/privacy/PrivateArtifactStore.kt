package com.subhrodip.placementportal.audit.privacy

import java.util.UUID

interface PrivateArtifactStore {
    fun put(artifactId: UUID, content: ByteArray, format: String)
    fun get(artifactId: UUID, format: String): ByteArray
    fun delete(artifactId: UUID, format: String)
}
