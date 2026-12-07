package com.subhrodip.placementportal.document

import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.time.Instant
import java.util.UUID

internal class DocumentServiceTest {
    @Test
    fun cleanUploadIsAvailableAndEquivalentRetryIsStable() {
        val database = JdbcStub()
        val store = RecordingStore()
        val service = DocumentService(database.dataSource(), store, scanner(ScanResult.CLEAN))
        val command = command("proof.pdf", "application/pdf", "clean")

        val first = service.upload(AUTHENTICATION, "document-key-1", command)
        val duplicate = service.upload(AUTHENTICATION, "document-key-1", command)
        val download = service.download(AUTHENTICATION, INSTITUTION_ID, first.documentId())

        assertEquals(first.documentId(), duplicate.documentId())
        assertEquals(DocumentState.AVAILABLE, duplicate.state())
        assertEquals(1, store.putKeys.size)
        assertEquals(1, database.outbox.size)
        assertNotNull(download.url())
        assertTrue(download.expiresAt().isAfter(Instant.now()))
        assertTrue(download.expiresAt().isBefore(Instant.now().plus(Duration.ofMinutes(5)).plusSeconds(1)))
        assertEquals(3, database.audits.size)
        assertTrue(database.audits.contains("UPLOAD:ACCEPTED"))
        assertTrue(database.audits.contains("SCAN:AVAILABLE"))
        assertTrue(database.audits.contains("DOWNLOAD:SUCCESS"))
    }

    @Test
    fun scanEventExcludesPiiBearingDocumentMetadata() {
        val database = JdbcStub()
        val service = DocumentService(database.dataSource(), RecordingStore(), scanner(ScanResult.CLEAN))

        service.upload(AUTHENTICATION, "document-key-privacy", command("passport.pdf", "application/pdf", "private"))

        val event = database.outbox.first()!!
        assertTrue(event.contains("\"documentId\""))
        assertTrue(event.contains("\"checksumSha256\""))
        assertTrue(!event.contains("ownerReference"))
        assertTrue(!event.contains("passport.pdf"))
        assertTrue(!event.contains("private"))
    }

    @Test
    fun changedIntentWithSameKeyIsRejected() {
        val database = JdbcStub()
        val service = DocumentService(database.dataSource(), RecordingStore(), scanner(ScanResult.CLEAN))
        service.upload(AUTHENTICATION, "document-key-2", command("proof.pdf", "application/pdf", "one"))

        val exception = assertThrows(DocumentException::class.java) {
            service.upload(AUTHENTICATION, "document-key-2", command("other.pdf", "application/pdf", "two"))
        }

        assertEquals(DocumentException.Code.IDEMPOTENCY_CONFLICT, exception.code())
    }

    @Test
    fun infectedUploadIsQuarantinedAndDownloadIsDenied() {
        val database = JdbcStub()
        val store = RecordingStore()
        val service = DocumentService(database.dataSource(), store, scanner(ScanResult.INFECTED))

        val view = service.upload(AUTHENTICATION, "document-key-3", command("bad.pdf", "application/pdf", "bad"))

        assertEquals(DocumentState.QUARANTINED, view.state())
        assertEquals(1, database.outbox.size)
        assertEquals(1, store.deletedKeys.size)
        assertTrue(database.audits.contains("UPLOAD:ACCEPTED"))
        assertTrue(database.audits.contains("SCAN:QUARANTINED"))
        assertEquals(
            DocumentException.Code.QUARANTINED,
            assertThrows(DocumentException::class.java) {
                service.download(AUTHENTICATION, INSTITUTION_ID, view.documentId())
            }.code()
        )
    }

    @Test
    fun unavailableScannerLeavesDocumentPending() {
        val database = JdbcStub()
        val service = DocumentService(database.dataSource(), RecordingStore(), scanner(ScanResult.UNAVAILABLE))

        val view = service.upload(AUTHENTICATION, "document-key-4", command("pending.pdf", "application/pdf", "pending"))

        assertEquals(DocumentState.PENDING_SCAN, view.state())
        assertTrue(database.audits.contains("SCAN:PENDING_SCAN"))
        assertEquals(
            DocumentException.Code.STORAGE_UNAVAILABLE,
            assertThrows(DocumentException::class.java) {
                service.download(AUTHENTICATION, INSTITUTION_ID, view.documentId())
            }.code()
        )
    }

    @Test
    fun storageFailureMarksDocumentFailedAndDoesNotIssueDownload() {
        val database = JdbcStub()
        val store = RecordingStore()
        store.failure = true
        val service = DocumentService(database.dataSource(), store, scanner(ScanResult.CLEAN))

        val exception = assertThrows(DocumentException::class.java) {
            service.upload(AUTHENTICATION, "document-key-5", command("broken.pdf", "application/pdf", "broken"))
        }

        assertEquals(DocumentException.Code.STORAGE_UNAVAILABLE, exception.code())
        assertEquals(DocumentState.FAILED, database.rows.values.first().state)
    }

    @Test
    fun scanStateFailureIsFailClosed() {
        val database = JdbcStub()
        database.failScanUpdate = true
        val service = DocumentService(database.dataSource(), RecordingStore(), scanner(ScanResult.CLEAN))

        assertEquals(
            DocumentException.Code.STORAGE_UNAVAILABLE,
            assertThrows(DocumentException::class.java) {
                service.upload(AUTHENTICATION, "document-key-8", command("scan.pdf", "application/pdf", "scan"))
            }.code()
        )
    }

    @Test
    fun databaseFailuresAndMissingIntentRemainFailClosed() {
        val connectionFailure = JdbcStub()
        connectionFailure.connectionFailure = true
        val service = DocumentService(connectionFailure.dataSource(), RecordingStore(), scanner(ScanResult.CLEAN))
        assertEquals(
            DocumentException.Code.STORAGE_UNAVAILABLE,
            assertThrows(DocumentException::class.java) {
                service.findById(UUID.randomUUID(), INSTITUTION_ID)
            }.code()
        )
        assertEquals(
            DocumentException.Code.STORAGE_UNAVAILABLE,
            assertThrows(DocumentException::class.java) {
                service.download(AUTHENTICATION, INSTITUTION_ID, UUID.randomUUID())
            }.code()
        )

        val missingIntent = JdbcStub()
        val missingIntentService = DocumentService(missingIntent.dataSource(), RecordingStore(), scanner(ScanResult.CLEAN))
        missingIntentService.upload(AUTHENTICATION, "document-key-9", command("intent.pdf", "application/pdf", "one"))
        missingIntent.omitIntent = true
        assertEquals(
            DocumentException.Code.STORAGE_UNAVAILABLE,
            assertThrows(DocumentException::class.java) {
                missingIntentService.upload(AUTHENTICATION, "document-key-9", command("intent.pdf", "application/pdf", "one"))
            }.code()
        )
    }

    @Test
    fun rollbackFailureDoesNotExposeStorageState() {
        val database = JdbcStub()
        database.rollbackFailure = true
        val store = RecordingStore()
        store.failure = true
        val service = DocumentService(database.dataSource(), store, scanner(ScanResult.CLEAN))

        assertEquals(
            DocumentException.Code.STORAGE_UNAVAILABLE,
            assertThrows(DocumentException::class.java) {
                service.upload(AUTHENTICATION, "document-key-10", command("rollback.pdf", "application/pdf", "rollback"))
            }.code()
        )
    }

    @Test
    fun crossTenantAccessIsDeniedAndMissingDocumentIsHidden() {
        val database = JdbcStub()
        val service = DocumentService(database.dataSource(), RecordingStore(), scanner(ScanResult.CLEAN))
        val view = service.upload(AUTHENTICATION, "document-key-6", command("proof.pdf", "application/pdf", "tenant"))
        val otherTenant = Authentication.build("subject", mapOf("institution_id" to UUID.randomUUID().toString()))

        assertEquals(
            DocumentException.Code.FORBIDDEN,
            assertThrows(DocumentException::class.java) {
                service.download(otherTenant, INSTITUTION_ID, view.documentId())
            }.code()
        )
        assertEquals(
            DocumentException.Code.NOT_FOUND,
            assertThrows(DocumentException::class.java) {
                service.findById(UUID.randomUUID(), INSTITUTION_ID)
            }.code()
        )
        assertEquals(
            DocumentException.Code.NOT_FOUND,
            assertThrows(DocumentException::class.java) {
                service.download(AUTHENTICATION, INSTITUTION_ID, UUID.randomUUID())
            }.code()
        )
    }

    @Test
    fun expiredCapabilityIsDeniedBeforeDownloadAudit() {
        val database = JdbcStub()
        val store = RecordingStore()
        store.expiredCapability = true
        val service = DocumentService(database.dataSource(), store, scanner(ScanResult.CLEAN))
        val view = service.upload(
            AUTHENTICATION, "document-key-expired", command("proof.pdf", "application/pdf", "expired")
        )

        assertEquals(
            DocumentException.Code.EXPIRED,
            assertThrows(DocumentException::class.java) {
                service.download(AUTHENTICATION, INSTITUTION_ID, view.documentId())
            }.code()
        )
        assertTrue(database.audits.contains("UPLOAD:ACCEPTED"))
        assertTrue(database.audits.contains("SCAN:AVAILABLE"))
        assertTrue(!database.audits.contains("DOWNLOAD:SUCCESS"))
    }

    @Test
    fun failedUploadCanBeRetriedWithSameIdempotencyKey() {
        val database = JdbcStub()
        val store = RecordingStore()
        store.failure = true
        val service = DocumentService(database.dataSource(), store, scanner(ScanResult.CLEAN))
        val command = command("retry.pdf", "application/pdf", "retry-bytes")

        assertThrows(DocumentException::class.java) {
            service.upload(AUTHENTICATION, "document-key-retry", command)
        }
        assertEquals(DocumentState.FAILED, database.rows.values.first().state)

        store.failure = false
        val retried = service.upload(AUTHENTICATION, "document-key-retry", command)
        assertEquals(DocumentState.AVAILABLE, retried.state())
        assertEquals(1, database.rows.size)
    }

    @Test
    fun infectedObjectIsDeletedFromStoreEvenIfScanStateUpdateFails() {
        val database = JdbcStub()
        database.failScanUpdate = true
        val store = RecordingStore()
        val service = DocumentService(database.dataSource(), store, scanner(ScanResult.INFECTED))

        assertEquals(
            DocumentException.Code.STORAGE_UNAVAILABLE,
            assertThrows(DocumentException::class.java) {
                service.upload(AUTHENTICATION, "document-key-infected-fail", command("bad.pdf", "application/pdf", "bad"))
            }.code()
        )
        assertEquals(1, store.deletedKeys.size)
    }

    @Test
    fun uniqueConstraintViolationOnInsertReReadsExistingDocument() {
        val database = JdbcStub()
        val store = RecordingStore()
        val service = DocumentService(database.dataSource(), store, scanner(ScanResult.CLEAN))
        val command = command("concurrent.pdf", "application/pdf", "concurrent")
        val existing = service.upload(AUTHENTICATION, "document-key-concurrent", command)

        val racingDatabase = JdbcStub()
        racingDatabase.rows.putAll(database.rows)
        racingDatabase.hideIdempotencyLookupOnce = true
        racingDatabase.uniqueViolationOnInsert = true
        val racingService = DocumentService(racingDatabase.dataSource(), store, scanner(ScanResult.CLEAN))

        val view = racingService.upload(AUTHENTICATION, "document-key-concurrent", command)
        assertEquals(existing.documentId(), view.documentId())
    }

    internal class RecordingStore : ObjectStore {
        val putKeys: MutableList<String> = ArrayList()
        val deletedKeys: MutableList<String> = ArrayList()
        var failure: Boolean = false
        var expiredCapability: Boolean = false

        override fun put(objectKey: String, content: ByteArray, contentType: String) {
            if (failure) {
                throw DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE)
            }
            putKeys.add(objectKey)
        }

        override fun delete(objectKey: String) {
            deletedKeys.add(objectKey)
        }

        override fun issueDownload(documentId: UUID, objectKey: String, lifetime: Duration): DownloadCapability {
            return DownloadCapability(
                documentId,
                "https://storage.invalid/$objectKey",
                if (expiredCapability) Instant.now().minusSeconds(1) else Instant.now().plus(lifetime)
            )
        }
    }

    private companion object {
        val INSTITUTION_ID: UUID = UUID.randomUUID()
        val AUTHENTICATION: Authentication = Authentication.build(
            "subject",
            mapOf("institution_id" to INSTITUTION_ID.toString())
        )

        fun scanner(result: ScanResult): VirusScanner {
            return object : VirusScanner {
                override fun scan(content: ByteArray): ScanResult = result
            }
        }

        fun command(filename: String, contentType: String, text: String): DocumentUploadCommand {
            val content = text.toByteArray(StandardCharsets.UTF_8)
            return DocumentUploadCommand(
                INSTITUTION_ID, "application-1", filename, contentType,
                DocumentValidator.sha256(content), content
            )
        }
    }
}
