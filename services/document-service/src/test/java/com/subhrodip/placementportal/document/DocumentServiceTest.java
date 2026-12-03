package com.subhrodip.placementportal.document;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class DocumentServiceTest {
    private static final UUID INSTITUTION_ID = UUID.randomUUID();
    private static final Authentication AUTHENTICATION = Authentication.build("subject",
            Map.of("institution_id", INSTITUTION_ID.toString()));

    @Test
    void cleanUploadIsAvailableAndEquivalentRetryIsStable() {
        JdbcStub database = new JdbcStub();
        RecordingStore store = new RecordingStore();
        DocumentService service = new DocumentService(database.dataSource(), store, content -> ScanResult.CLEAN);
        DocumentUploadCommand command = command("proof.pdf", "application/pdf", "clean");

        DocumentView first = service.upload(AUTHENTICATION, "document-key-1", command);
        DocumentView duplicate = service.upload(AUTHENTICATION, "document-key-1", command);
        DownloadCapability download = service.download(AUTHENTICATION, INSTITUTION_ID, first.documentId());

        assertEquals(first.documentId(), duplicate.documentId());
        assertEquals(DocumentState.AVAILABLE, duplicate.state());
        assertEquals(1, store.putKeys.size());
        assertEquals(1, database.outbox.size());
        assertNotNull(download.url());
        assertTrue(download.expiresAt().isAfter(Instant.now()));
        assertTrue(download.expiresAt().isBefore(Instant.now().plus(Duration.ofMinutes(5)).plusSeconds(1)));
        assertEquals(3, database.audits.size());
        assertTrue(database.audits.contains("UPLOAD:ACCEPTED"));
        assertTrue(database.audits.contains("SCAN:AVAILABLE"));
        assertTrue(database.audits.contains("DOWNLOAD:SUCCESS"));
    }

    @Test
    void scanEventExcludesPiiBearingDocumentMetadata() {
        JdbcStub database = new JdbcStub();
        DocumentService service = new DocumentService(database.dataSource(), new RecordingStore(), content -> ScanResult.CLEAN);

        service.upload(AUTHENTICATION, "document-key-privacy", command("passport.pdf", "application/pdf", "private"));

        String event = database.outbox.getFirst();
        assertTrue(event.contains("\"documentId\""));
        assertTrue(event.contains("\"checksumSha256\""));
        assertTrue(!event.contains("ownerReference"));
        assertTrue(!event.contains("passport.pdf"));
        assertTrue(!event.contains("private"));
    }

    @Test
    void changedIntentWithSameKeyIsRejected() {
        JdbcStub database = new JdbcStub();
        DocumentService service = new DocumentService(database.dataSource(), new RecordingStore(), content -> ScanResult.CLEAN);
        service.upload(AUTHENTICATION, "document-key-2", command("proof.pdf", "application/pdf", "one"));

        DocumentException exception = assertThrows(DocumentException.class,
                () -> service.upload(AUTHENTICATION, "document-key-2", command("other.pdf", "application/pdf", "two")));

        assertEquals(DocumentException.Code.IDEMPOTENCY_CONFLICT, exception.code());
    }

    @Test
    void infectedUploadIsQuarantinedAndDownloadIsDenied() {
        JdbcStub database = new JdbcStub();
        RecordingStore store = new RecordingStore();
        DocumentService service = new DocumentService(database.dataSource(), store, content -> ScanResult.INFECTED);

        DocumentView view = service.upload(AUTHENTICATION, "document-key-3", command("bad.pdf", "application/pdf", "bad"));

        assertEquals(DocumentState.QUARANTINED, view.state());
        assertEquals(1, database.outbox.size());
        assertEquals(1, store.deletedKeys.size());
        assertTrue(database.audits.contains("UPLOAD:ACCEPTED"));
        assertTrue(database.audits.contains("SCAN:QUARANTINED"));
        assertEquals(DocumentException.Code.QUARANTINED,
                assertThrows(DocumentException.class,
                        () -> service.download(AUTHENTICATION, INSTITUTION_ID, view.documentId())).code());
    }

    @Test
    void unavailableScannerLeavesDocumentPending() {
        JdbcStub database = new JdbcStub();
        DocumentService service = new DocumentService(database.dataSource(), new RecordingStore(), content -> ScanResult.UNAVAILABLE);

        DocumentView view = service.upload(AUTHENTICATION, "document-key-4", command("pending.pdf", "application/pdf", "pending"));

        assertEquals(DocumentState.PENDING_SCAN, view.state());
        assertTrue(database.audits.contains("SCAN:PENDING_SCAN"));
        assertEquals(DocumentException.Code.STORAGE_UNAVAILABLE,
                assertThrows(DocumentException.class,
                        () -> service.download(AUTHENTICATION, INSTITUTION_ID, view.documentId())).code());
    }

    @Test
    void storageFailureMarksDocumentFailedAndDoesNotIssueDownload() {
        JdbcStub database = new JdbcStub();
        RecordingStore store = new RecordingStore();
        store.failure = true;
        DocumentService service = new DocumentService(database.dataSource(), store, content -> ScanResult.CLEAN);

        DocumentException exception = assertThrows(DocumentException.class,
                () -> service.upload(AUTHENTICATION, "document-key-5", command("broken.pdf", "application/pdf", "broken")));

        assertEquals(DocumentException.Code.STORAGE_UNAVAILABLE, exception.code());
        assertEquals(DocumentState.FAILED, database.rows.values().iterator().next().state);
    }

    @Test
    void scanStateFailureIsFailClosed() {
        JdbcStub database = new JdbcStub();
        database.failScanUpdate = true;
        DocumentService service = new DocumentService(database.dataSource(), new RecordingStore(), content -> ScanResult.CLEAN);

        assertEquals(DocumentException.Code.STORAGE_UNAVAILABLE,
                assertThrows(DocumentException.class,
                        () -> service.upload(AUTHENTICATION, "document-key-8", command("scan.pdf", "application/pdf", "scan"))).code());
    }

    @Test
    void databaseFailuresAndMissingIntentRemainFailClosed() {
        JdbcStub connectionFailure = new JdbcStub();
        connectionFailure.connectionFailure = true;
        DocumentService service = new DocumentService(connectionFailure.dataSource(), new RecordingStore(), content -> ScanResult.CLEAN);
        assertEquals(DocumentException.Code.STORAGE_UNAVAILABLE,
                assertThrows(DocumentException.class,
                        () -> service.findById(UUID.randomUUID(), INSTITUTION_ID)).code());
        assertEquals(DocumentException.Code.STORAGE_UNAVAILABLE,
                assertThrows(DocumentException.class,
                        () -> service.download(AUTHENTICATION, INSTITUTION_ID, UUID.randomUUID())).code());

        JdbcStub missingIntent = new JdbcStub();
        DocumentService missingIntentService = new DocumentService(missingIntent.dataSource(), new RecordingStore(), content -> ScanResult.CLEAN);
        missingIntentService.upload(AUTHENTICATION, "document-key-9", command("intent.pdf", "application/pdf", "one"));
        missingIntent.omitIntent = true;
        assertEquals(DocumentException.Code.STORAGE_UNAVAILABLE,
                assertThrows(DocumentException.class,
                        () -> missingIntentService.upload(AUTHENTICATION, "document-key-9", command("intent.pdf", "application/pdf", "one"))).code());
    }

    @Test
    void rollbackFailureDoesNotExposeStorageState() {
        JdbcStub database = new JdbcStub();
        database.rollbackFailure = true;
        RecordingStore store = new RecordingStore();
        store.failure = true;
        DocumentService service = new DocumentService(database.dataSource(), store, content -> ScanResult.CLEAN);

        assertEquals(DocumentException.Code.STORAGE_UNAVAILABLE,
                assertThrows(DocumentException.class,
                        () -> service.upload(AUTHENTICATION, "document-key-10", command("rollback.pdf", "application/pdf", "rollback"))).code());
    }

    @Test
    void crossTenantAccessIsDeniedAndMissingDocumentIsHidden() {
        JdbcStub database = new JdbcStub();
        DocumentService service = new DocumentService(database.dataSource(), new RecordingStore(), content -> ScanResult.CLEAN);
        DocumentView view = service.upload(AUTHENTICATION, "document-key-6", command("proof.pdf", "application/pdf", "tenant"));
        Authentication otherTenant = Authentication.build("subject", Map.of("institution_id", UUID.randomUUID().toString()));

        assertEquals(DocumentException.Code.FORBIDDEN,
                assertThrows(DocumentException.class,
                        () -> service.download(otherTenant, INSTITUTION_ID, view.documentId())).code());
        assertEquals(DocumentException.Code.NOT_FOUND,
                assertThrows(DocumentException.class,
                        () -> service.findById(UUID.randomUUID(), INSTITUTION_ID)).code());
        assertEquals(DocumentException.Code.NOT_FOUND,
                assertThrows(DocumentException.class,
                        () -> service.download(AUTHENTICATION, INSTITUTION_ID, UUID.randomUUID())).code());
    }

    @Test
    void expiredCapabilityIsDeniedBeforeDownloadAudit() {
        JdbcStub database = new JdbcStub();
        RecordingStore store = new RecordingStore();
        store.expiredCapability = true;
        DocumentService service = new DocumentService(database.dataSource(), store, content -> ScanResult.CLEAN);
        DocumentView view = service.upload(AUTHENTICATION, "document-key-expired", command("proof.pdf",
                "application/pdf", "expired"));

        assertEquals(DocumentException.Code.EXPIRED,
                assertThrows(DocumentException.class,
                        () -> service.download(AUTHENTICATION, INSTITUTION_ID, view.documentId())).code());
        assertTrue(database.audits.contains("UPLOAD:ACCEPTED"));
        assertTrue(database.audits.contains("SCAN:AVAILABLE"));
        assertTrue(!database.audits.contains("DOWNLOAD:SUCCESS"));
    }

    private static DocumentUploadCommand command(String filename, String contentType, String text) {
        byte[] content = text.getBytes(StandardCharsets.UTF_8);
        return new DocumentUploadCommand(INSTITUTION_ID, "application-1", filename, contentType,
                DocumentValidator.sha256(content), content);
    }

    static final class RecordingStore implements ObjectStore {
        final List<String> putKeys = new ArrayList<>();
        final List<String> deletedKeys = new ArrayList<>();
        boolean failure;
        boolean expiredCapability;

        @Override
        public void put(String objectKey, byte[] content, String contentType) {
            if (failure) {
                throw new DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE);
            }
            putKeys.add(objectKey);
        }

        @Override
        public void delete(String objectKey) {
            deletedKeys.add(objectKey);
        }

        @Override
        public DownloadCapability issueDownload(UUID documentId, String objectKey, Duration lifetime) {
            return new DownloadCapability(documentId, "https://storage.invalid/" + objectKey,
                    expiredCapability ? Instant.now().minusSeconds(1) : Instant.now().plus(lifetime));
        }
    }
}
