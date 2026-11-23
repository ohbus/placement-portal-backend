package com.subhrodip.placementportal.access;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.http.HttpStatus;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Singleton
public final class InstitutionService {
    private final DataSource dataSource;
    private final ObjectMapper objectMapper;
    private final AuthorizationService authorizationService;

    public InstitutionService(DataSource dataSource, ObjectMapper objectMapper, AuthorizationService authorizationService) {
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;
        this.authorizationService = authorizationService;
    }

    public InstitutionPage list(Authentication authentication, int requestedLimit, String cursor, String reason) {
        int limit = Math.min(Math.max(requestedLimit, 1), 100);
        AuthorizationService.Principal principal = authorizationService.principal(authentication);
        if (!principal.superAdmin()) {
            throw new AuthorizationService.AccessDeniedException("institution scope is required");
        }
        if (!principal.mfaRecent() || reason == null || reason.isBlank()) {
            throw new AuthorizationService.AccessDeniedException("global institution access requires recent MFA and reason");
        }

        UUID after = parseCursor(cursor);
        String sql = after == null
                ? "select institution_id, name, type, awarding_institution_id, active from institutions order by institution_id limit ?"
                : "select institution_id, name, type, awarding_institution_id, active from institutions where institution_id > ? order by institution_id limit ?";
        List<Institution> items = new ArrayList<>();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            if (after == null) {
                statement.setInt(1, limit + 1);
            } else {
                statement.setObject(1, after);
                statement.setInt(2, limit + 1);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    items.add(readInstitution(resultSet));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("institution query failed", e);
        }
        boolean hasNext = items.size() > limit;
        if (hasNext) {
            items = new ArrayList<>(items.subList(0, limit));
        }
        String nextCursor = hasNext ? items.get(items.size() - 1).institutionId().toString() : null;
        return new InstitutionPage(items, limit, nextCursor, hasNext);
    }

    public CreateResult create(Authentication authentication, InstitutionCommand command, String idempotencyKey,
                               UUID correlationId, UUID causationId, String traceparent) {
        if (command == null) {
            throw new InvalidRequestException("request body is required");
        }
        validate(command);
        authorizationService.requireGlobalMutation(authentication, command.reason());
        String intentHash = sha256(command.name() + "|" + command.type() + "|" + command.awardingInstitutionId());
        UUID institutionId = UUID.randomUUID();
        Institution institution = new Institution(institutionId, command.name().trim(), command.type(),
                command.awardingInstitutionId(), true);
        String resultJson;
        try {
            resultJson = objectMapper.writeValueAsString(institution);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("institution response serialization failed", e);
        }

        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                IdempotencyResult prior = findIdempotency(connection, idempotencyKey, intentHash);
                if (prior != null) {
                    connection.commit();
                    try {
                        return new CreateResult(objectMapper.readValue(prior.resultJson(), Institution.class), true);
                    } catch (JsonProcessingException e) {
                        throw new IllegalStateException("stored idempotency result is invalid", e);
                    }
                }

                validateAwardingInstitution(connection, institutionId, command);
                insertInstitution(connection, institution);
                String eventId = UUID.randomUUID().toString();
                String event = eventPayload(eventId, institution, authentication, correlationId, causationId, traceparent);
                insertOutbox(connection, eventId, "topology.institution.v1", institutionId.toString(), event);
                insertAudit(connection, authentication, institution.institutionId(), "topology.institution.create", "SUCCESS",
                        command.reason(), correlationId, traceparent);
                insertIdempotency(connection, idempotencyKey, intentHash, resultJson);
                connection.commit();
                return new CreateResult(institution, false);
            } catch (RuntimeException | SQLException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("institution mutation failed", e);
        }
    }

    private void validate(InstitutionCommand command) {
        if (command == null || command.name() == null || command.name().isBlank() || command.name().length() > 200) {
            throw new InvalidRequestException("name is required and must be at most 200 characters");
        }
        if (command.type() == null || !List.of("UNIVERSITY", "COLLEGE", "CAMPUS").contains(command.type())) {
            throw new InvalidRequestException("type must be UNIVERSITY, COLLEGE, or CAMPUS");
        }
        if (!"MFA_RECENT".equals(command.mfaAssurance())) {
            throw new InvalidRequestException("mfaAssurance must be MFA_RECENT");
        }
    }

    private static void validateAwardingInstitution(Connection connection, UUID institutionId, InstitutionCommand command) throws SQLException {
        if (command.awardingInstitutionId() == null) {
            return;
        }
        if (institutionId.equals(command.awardingInstitutionId())) {
            throw new InvalidRequestException("institution cannot award itself");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "select type, active from institutions where institution_id = ?")) {
            statement.setObject(1, command.awardingInstitutionId());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new InvalidRequestException("awarding institution does not exist");
                }
                if (!resultSet.getBoolean("active")) {
                    throw new InvalidRequestException("awarding institution is inactive");
                }
                if (!"UNIVERSITY".equals(resultSet.getString("type"))) {
                    throw new InvalidRequestException("awarding institution must be a university");
                }
            }
        }
    }

    private static void insertInstitution(Connection connection, Institution institution) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into institutions(institution_id, name, type, awarding_institution_id, active, created_at, updated_at) values (?, ?, ?, ?, ?, ?, ?)")) {
            statement.setObject(1, institution.institutionId());
            statement.setString(2, institution.name());
            statement.setString(3, institution.type());
            statement.setObject(4, institution.awardingInstitutionId());
            statement.setBoolean(5, institution.active());
            statement.setObject(6, Instant.now());
            statement.setObject(7, Instant.now());
            statement.executeUpdate();
        }
    }

    private static void insertOutbox(Connection connection, String eventId, String topic, String key, String payload) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into outbox_events(event_id, topic, event_key, payload, attempts, available_at) values (?, ?, ?, cast(? as jsonb), 0, now())")) {
            statement.setObject(1, UUID.fromString(eventId));
            statement.setString(2, topic);
            statement.setString(3, key);
            statement.setString(4, payload);
            statement.executeUpdate();
        }
    }

    private static void insertIdempotency(Connection connection, String key, String intentHash, String resultJson) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into idempotency_records(idempotency_key, intent_hash, result_json, created_at) values (?, ?, cast(? as jsonb), now())")) {
            statement.setString(1, key);
            statement.setString(2, intentHash);
            statement.setString(3, resultJson);
            statement.executeUpdate();
        }
    }

    private static IdempotencyResult findIdempotency(Connection connection, String key, String intentHash) throws SQLException {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new InvalidRequestException("Idempotency-Key must be between 8 and 128 characters");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "select intent_hash, result_json::text from idempotency_records where idempotency_key = ?")) {
            statement.setString(1, key);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                if (!intentHash.equals(resultSet.getString("intent_hash"))) {
                    throw new ConflictException("Idempotency-Key was reused with different intent");
                }
                return new IdempotencyResult(resultSet.getString("result_json"));
            }
        }
    }

    private String eventPayload(String eventId, Institution institution, Authentication authentication,
                                UUID correlationId, UUID causationId, String traceparent) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("specversion", "1.0");
        event.put("id", eventId);
        event.put("type", "topology.institution.created");
        event.put("source", "platform-access-service");
        event.put("time", Instant.now().toString());
        event.put("subject", "institution");
        event.put("schemaVersion", "v1");
        event.put("aggregateId", institution.institutionId().toString());
        event.put("institutionId", institution.institutionId().toString());
        event.put("actorId", authentication.getName());
        event.put("correlationId", correlationId.toString());
        event.put("causationId", causationId.toString());
        event.put("datacontenttype", "application/json");
        if (traceparent != null) {
            event.put("traceparent", traceparent);
        }
        event.put("data", Map.of(
                "institutionId", institution.institutionId().toString(),
                "name", institution.name(),
                "type", institution.type(),
                "active", institution.active()));
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("topology event serialization failed", e);
        }
    }

    public void recordDenied(Authentication authentication, String action, String reason, UUID correlationId,
                             String traceparent) {
        AuthorizationService.Principal principal = authorizationService.principal(authentication);
        try (Connection connection = dataSource.getConnection()) {
            insertAudit(connection, authentication, null, action, "DENIED", reason, correlationId, traceparent);
        } catch (SQLException e) {
            throw new IllegalStateException("denial audit failed", e);
        }
    }

    private static void insertAudit(Connection connection, Authentication authentication, UUID targetId, String action,
                                    String outcome, String reason, UUID correlationId, String traceparent) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into audit_records(audit_id, actor_id, action, target_id, outcome, reason, correlation_id, traceparent, created_at) values (?, ?, ?, ?, ?, ?, ?, ?, now())")) {
            statement.setObject(1, UUID.randomUUID());
            statement.setString(2, authentication.getName());
            statement.setString(3, action);
            statement.setObject(4, targetId);
            statement.setString(5, outcome);
            statement.setString(6, reason);
            statement.setObject(7, correlationId);
            statement.setString(8, traceparent);
            statement.executeUpdate();
        }
    }

    private static Institution readInstitution(ResultSet resultSet) throws SQLException {
        return new Institution(
                resultSet.getObject("institution_id", UUID.class),
                resultSet.getString("name"),
                resultSet.getString("type"),
                resultSet.getObject("awarding_institution_id", UUID.class),
                resultSet.getBoolean("active"));
    }

    private static UUID parseCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(cursor);
        } catch (IllegalArgumentException e) {
            throw new InvalidRequestException("cursor must be a UUID");
        }
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte item : digest) {
                result.append(String.format("%02x", item));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    public record CreateResult(Institution institution, boolean duplicate) {
    }

    private record IdempotencyResult(String resultJson) {
    }

    public static final class InvalidRequestException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public InvalidRequestException(String message) {
            super(message);
        }
    }

    public static final class ConflictException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public ConflictException(String message) {
            super(message);
        }
    }
}
