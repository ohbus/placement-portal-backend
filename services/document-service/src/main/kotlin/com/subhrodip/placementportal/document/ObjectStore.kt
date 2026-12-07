package com.subhrodip.placementportal.document

import java.time.Duration
import java.util.UUID

interface ObjectStore {
    fun put(objectKey: String, content: ByteArray, contentType: String)
    fun delete(objectKey: String)
    fun issueDownload(documentId: UUID, objectKey: String, lifetime: Duration): DownloadCapability
}
