package com.subhrodip.placementportal.document;

import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Singleton
public final class DocumentService {
    private static final Duration DOWNLOAD_LIFETIME = Duration.ofMinutes(5);

    private final DataSource dataSource;
    private final ObjectStore objectStore;
    private final VirusScanner virusScanner;

    public DocumentService(DataSource dataSource, ObjectStore objectStore, VirusScanner virusScanner) {
        this.dataSource = dataSource;
        this.objectStore = objectStore;
        this.virusScanner = virusScanner;
    }

    public DocumentView upload(Authentication authentication, String idempotencyKey,
                               DocumentUploadCommand command) {
        authorize(authentication, command == null ? null : command.institutionId());
        DocumentValidator.validate(idempotencyKey, command);
        String checksum = DocumentValidator.sha256(command.content());
        String intentHash = DocumentValidator.intentHash(command);

        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                DocumentView prior = findByKey(connection, command.institutionId(), idempotencyKey);
                if (prior != null) {
                    String priorIntent = findIntentHash(connection, command.institutionId(), idempotencyKey);
                    if (!intentHash.equals(priorIntent)) {
                        throw new DocumentException(DocumentException.Code.IDEMPOTENCY_CONFLICT);
                    }
                    connection.commit();
                    return prior;
                }

                UUID documentId = UUID.randomUUID();
                String objectKey = command.institutionId() + "/" + documentId;
                insertPending(connection, documentId, command, idempotencyKey, intentHash, objectKey, checksum);
                audit(connection, documentId, command.institutionId(), "UPLOAD", "ACCEPTED");
                connection.commit();

                try {
                    objectStore.put(objectKey, command.content(), command.contentType());
                } catch (DocumentException exception) {
                    markFailed(documentId, exception.code().name());
                    throw exception;
                }

                ScanResult scanResult = virusScanner.scan(command.content());
                DocumentState state = switch (scanResult) {
                    case CLEAN -> DocumentState.AVAILABLE;
                    case INFECTED -> DocumentState.QUARANTINED;
                    case UNAVAILABLE -> DocumentState.PENDING_SCAN;
                };
                updateScanState(documentId, command, state, scanResult.name());
                if (state == DocumentState.QUARANTINED) {
                    objectStore.delete(objectKey);
                }
                return findById(documentId, command.institutionId());
            } catch (RuntimeException | SQLException exception) {
                rollback(connection);
                throw exception;
            }
        } catch (SQLException exception) {
            throw new DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE);
        }
    }

    public DownloadCapability download(Authentication authentication, UUID institutionId, UUID documentId) {
        authorize(authentication, institutionId);
        try (Connection connection = dataSource.getConnection()) {
            String sql = "select object_key, state from documents where document_id = ? and institution_id = ?";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setObject(1, documentId);
                statement.setObject(2, institutionId);
                try (ResultSet resultSet = statement.executeQuery()) {
                    if (!resultSet.next()) {
                        throw new DocumentException(DocumentException.Code.NOT_FOUND);
                    }
                    DocumentState state = DocumentState.valueOf(resultSet.getString("state"));
                    if (state != DocumentState.AVAILABLE) {
                        throw new DocumentException(state == DocumentState.QUARANTINED
                                ? DocumentException.Code.QUARANTINED
                                : DocumentException.Code.STORAGE_UNAVAILABLE);
                    }
                    DownloadCapability capability = objectStore.issueDownload(documentId,
                            resultSet.getString("object_key"), DOWNLOAD_LIFETIME);
                    if (capability.expiresAt() == null || !capability.expiresAt().isAfter(Instant.now())) {
                        throw new DocumentException(DocumentException.Code.EXPIRED);
                    }
                    audit(connection, documentId, institutionId, "DOWNLOAD", "SUCCESS");
                    return capability;
                }
            }
        } catch (SQLException exception) {
            throw new DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE);
        }
    }

    public DocumentView findById(UUID documentId, UUID institutionId) {
        try (Connection connection = dataSource.getConnection()) {
            DocumentView view = findById(connection, documentId, institutionId);
            if (view == null) {
                throw new DocumentException(DocumentException.Code.NOT_FOUND);
            }
            return view;
        } catch (SQLException exception) {
            throw new DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE);
        }
    }

    static void authorize(Authentication authentication, UUID institutionId) {
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()
                || institutionId == null) {
            throw new DocumentException(DocumentException.Code.FORBIDDEN);
        }
        Object claim = authentication.getAttributes().get("institution_id");
        if (claim == null || !institutionId.toString().equalsIgnoreCase(claim.toString())) {
            throw new DocumentException(DocumentException.Code.FORBIDDEN);
        }
    }

    private static void insertPending(Connection connection, UUID documentId, DocumentUploadCommand command,
                                      String idempotencyKey, String intentHash, String objectKey, String checksum)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into documents(document_id, institution_id, owner_reference, filename, content_type, "
                        + "checksum_sha256, object_key, state, idempotency_key, intent_hash, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?, 'PENDING_SCAN', ?, ?, now(), now())")) {
            statement.setObject(1, documentId);
            statement.setObject(2, command.institutionId());
            statement.setString(3, command.ownerReference());
            statement.setString(4, command.filename());
            statement.setString(5, command.contentType());
            statement.setString(6, checksum);
            statement.setString(7, objectKey);
            statement.setString(8, idempotencyKey);
            statement.setString(9, intentHash);
            statement.executeUpdate();
        }
    }

    private void updateScanState(UUID documentId, DocumentUploadCommand command, DocumentState state, String detail) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(
                    "update documents set state = ?, scan_detail = ?, updated_at = now() where document_id = ?")) {
                statement.setString(1, state.name());
                statement.setString(2, detail);
                statement.setObject(3, documentId);
                statement.executeUpdate();
            }
            audit(connection, documentId, command.institutionId(), "SCAN", state.name());
            if (state != DocumentState.PENDING_SCAN) {
                insertScanEvent(connection, documentId, command, state);
            }
            connection.commit();
        } catch (SQLException exception) {
            throw new DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE);
        }
    }

    private static void insertScanEvent(Connection connection, UUID documentId,
                                         DocumentUploadCommand command, DocumentState state) throws SQLException {
        UUID eventId = UUID.randomUUID();
        Instant eventTime = Instant.now();
        Instant expiresAt = eventTime.plus(Duration.ofDays(30));
        String payload = "{\"specversion\":\"1.0\",\"id\":\"" + eventId
                + "\",\"type\":\"document.scan.completed\",\"source\":\"document-service\","
                + "\"time\":\"" + eventTime + "\",\"subject\":\"document/" + documentId
                + "\",\"schemaVersion\":\"v1\",\"aggregateId\":\"" + documentId
                + "\",\"institutionId\":\"" + command.institutionId()
                + "\",\"actorId\":\"document-service\",\"correlationId\":\"" + eventId
                + "\",\"causationId\":\"" + eventId
                + "\",\"datacontenttype\":\"application/json\",\"data\":{\"documentId\":\""
                + documentId + "\",\"institutionId\":\"" + command.institutionId()
                + "\",\"scanStatus\":\"" + state.name() + "\",\"checksumSha256\":\""
                + command.checksumSha256().toLowerCase(Locale.ROOT) + "\",\"ownerHash\":\""
                + DocumentValidator.sha256(command.ownerReference().getBytes(StandardCharsets.UTF_8))
                + "\",\"expiresAt\":\"" + expiresAt + "\"}}";
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into document_outbox(event_id, document_id, institution_id, event_type, payload, created_at) "
                        + "values (?, ?, ?, ?, cast(? as jsonb), now()) on conflict (document_id, event_type) do nothing")) {
            statement.setObject(1, eventId);
            statement.setObject(2, documentId);
            statement.setObject(3, command.institutionId());
            statement.setString(4, "document.scan.completed");
            statement.setString(5, payload);
            statement.executeUpdate();
        }
    }

    private void markFailed(UUID documentId, String detail) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "update documents set state = 'FAILED', scan_detail = ?, updated_at = now() where document_id = ?")) {
            statement.setString(1, detail);
            statement.setObject(2, documentId);
            statement.executeUpdate();
        } catch (SQLException ignored) {
            // The original storage failure remains fail-closed; recovery tooling retries the row.
        }
    }

    private static void audit(Connection connection, UUID documentId, UUID institutionId, String action, String outcome)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into document_audit(document_id, institution_id, action, outcome, created_at) values (?, ?, ?, ?, now())")) {
            statement.setObject(1, documentId);
            statement.setObject(2, institutionId);
            statement.setString(3, action);
            statement.setString(4, outcome);
            statement.executeUpdate();
        }
    }

    private static DocumentView findById(Connection connection, UUID documentId, UUID institutionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select document_id, institution_id, owner_reference, filename, content_type, checksum_sha256, state "
                        + "from documents where document_id = ? and institution_id = ?")) {
            statement.setObject(1, documentId);
            statement.setObject(2, institutionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? read(resultSet) : null;
            }
        }
    }

    private static DocumentView findByKey(Connection connection, UUID institutionId, String idempotencyKey)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select document_id, institution_id, owner_reference, filename, content_type, checksum_sha256, state "
                        + "from documents where institution_id = ? and idempotency_key = ?")) {
            statement.setObject(1, institutionId);
            statement.setString(2, idempotencyKey);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? read(resultSet) : null;
            }
        }
    }

    private static String findIntentHash(Connection connection, UUID institutionId, String idempotencyKey)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select intent_hash from documents where institution_id = ? and idempotency_key = ?")) {
            statement.setObject(1, institutionId);
            statement.setString(2, idempotencyKey);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new DocumentException(DocumentException.Code.STORAGE_UNAVAILABLE);
                }
                return resultSet.getString(1);
            }
        }
    }

    private static DocumentView read(ResultSet resultSet) throws SQLException {
        return new DocumentView(resultSet.getObject("document_id", UUID.class),
                resultSet.getObject("institution_id", UUID.class), resultSet.getString("owner_reference"),
                resultSet.getString("filename"), resultSet.getString("content_type"),
                resultSet.getString("checksum_sha256"), DocumentState.valueOf(resultSet.getString("state")), null);
    }

    private static void rollback(Connection connection) {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // Preserve the original failure.
        }
    }
}
