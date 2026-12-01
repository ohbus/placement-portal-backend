package com.subhrodip.placementportal.access;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.security.authentication.Authentication;
import jakarta.transaction.Transactional;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Singleton
public class InstitutionService {
    private static final int MAX_PAGE_SIZE = 100;
    private static final String TOPOLOGY_EVENT_SCHEMA =
            "https://contracts.placementportal.local/json-schema/v1/topology-event.schema.json";
    private final DataSource dataSource;
    private final ObjectMapper objectMapper;
    private final AuthorizationService authorizationService;

    public InstitutionService(DataSource dataSource, ObjectMapper objectMapper, AuthorizationService authorizationService) {
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;
        this.authorizationService = authorizationService;
    }

    @Transactional
    public InstitutionPage list(Authentication authentication, int requestedLimit, String cursor, String reason,
                                UUID correlationId, String traceparent) {
        AccessReasonValidator.requireValid(reason);
        int limit = validateLimit(requestedLimit);
        AuthorizationService.Principal principal = authorizationService.principal(authentication);
        if (!principal.superAdmin()) {
            throw new AuthorizationService.AccessDeniedException(PlatformError.TOPOLOGY_SCOPE_DENIED);
        }
        if (!principal.mfaRecent()) {
            throw new AuthorizationService.AccessDeniedException(
                    PlatformError.MFA_REQUIRED);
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
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
        boolean hasNext = items.size() > limit;
        if (hasNext) {
            items = new ArrayList<>(items.subList(0, limit));
        }
        String nextCursor = hasNext ? items.get(items.size() - 1).institutionId().toString() : null;
        InstitutionPage page = new InstitutionPage(items, limit, nextCursor, hasNext);
        try (Connection connection = dataSource.getConnection()) {
            insertAudit(connection, authentication, null, "topology.institution.list", "SUCCESS", reason,
                    correlationId, traceparent);
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
        return page;
    }

    @Transactional
    public CreateResult create(Authentication authentication, InstitutionCommand command, String idempotencyKey,
                               UUID correlationId, UUID causationId, String traceparent) {
        if (command == null) {
            throw new InvalidRequestException(PlatformError.INVALID_REQUEST);
        }
        validate(command);
        authorizationService.requireGlobalMutation(authentication, command.reason());
        requireIdempotencyKey(idempotencyKey);
        String normalizedName = command.name().trim();
        String normalizedType = command.type().trim().toUpperCase(Locale.ROOT);
        String normalizedAwardingInstitution = command.awardingInstitutionId() == null
                ? null : command.awardingInstitutionId().toString();
        String normalizedReason = command.reason().trim();
        String normalizedMfaAssurance = command.mfaAssurance().trim();
        String intentHash = fingerprint(normalizedName, normalizedType, normalizedAwardingInstitution,
                normalizedReason, normalizedMfaAssurance);
        UUID institutionId = UUID.randomUUID();
        Institution institution = new Institution(institutionId, normalizedName, normalizedType,
                command.awardingInstitutionId(), true);
        String resultJson;
        try {
            resultJson = objectMapper.writeValueAsString(institution);
        } catch (JsonProcessingException e) {
            throw new PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e);
        }

        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                IdempotencyResult prior = claimIdempotency(connection, "topology.institution.create",
                        "GLOBAL_PROVIDER", null, idempotencyKey, intentHash, resultJson);
                if (prior != null) {
                    connection.commit();
                    try {
                        return new CreateResult(objectMapper.readValue(prior.resultJson(), Institution.class), true);
                    } catch (JsonProcessingException e) {
                        throw new PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e);
                    }
                }

                validateAwardingInstitution(connection, institutionId, command);
                insertInstitution(connection, institution);
                String eventId = UUID.randomUUID().toString();
                String event = eventPayload(eventId, institution, authentication, correlationId, causationId, traceparent);
                insertOutbox(connection, eventId, "topology.institution.v1", institutionId.toString(), event,
                        correlationId, traceparent);
                insertAudit(connection, authentication, institution.institutionId(), "topology.institution.create", "SUCCESS",
                        command.reason(), correlationId, traceparent);
                connection.commit();
                return new CreateResult(institution, false);
            } catch (RuntimeException | SQLException e) {
                connection.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
    }

    private void validate(InstitutionCommand command) {
        if (command == null || command.name() == null || command.name().isBlank() || command.name().length() > 200) {
            throw new InvalidRequestException(PlatformError.INVALID_REQUEST);
        }
        if (command.type() == null || !List.of("UNIVERSITY", "COLLEGE", "CAMPUS").contains(command.type())) {
            throw new InvalidRequestException(PlatformError.INVALID_REQUEST);
        }
        if (!"MFA_RECENT".equals(command.mfaAssurance())) {
            throw new InvalidRequestException(PlatformError.MFA_REQUIRED);
        }
    }

    private static void validateAwardingInstitution(Connection connection, UUID institutionId, InstitutionCommand command) throws SQLException {
        if (command.awardingInstitutionId() == null) {
            return;
        }
        if (institutionId.equals(command.awardingInstitutionId())) {
            throw new InvalidRequestException(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID);
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "select type, active from institutions where institution_id = ?")) {
            statement.setObject(1, command.awardingInstitutionId());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new InvalidRequestException(PlatformError.INSTITUTION_NOT_FOUND);
                }
                if (!resultSet.getBoolean("active")) {
                    throw new InvalidRequestException(PlatformError.INSTITUTION_INACTIVE);
                }
                if (!"UNIVERSITY".equals(resultSet.getString("type"))) {
                    throw new InvalidRequestException(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID);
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
            Timestamp now = Timestamp.from(Instant.now());
            statement.setTimestamp(6, now);
            statement.setTimestamp(7, now);
            statement.executeUpdate();
        }
    }

    private static void insertOutbox(Connection connection, String eventId, String topic, String key, String payload,
                                     UUID correlationId, String traceparent) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                insert into outbox_events(event_id, topic, event_key, payload, attempts, available_at, correlation_id,
                    traceparent, retryable, max_attempts, retry_status)
                values (?, ?, ?, cast(? as jsonb), 0, now(), ?, ?, true, 5, 'PENDING')
                """)) {
            statement.setObject(1, UUID.fromString(eventId));
            statement.setString(2, topic);
            statement.setString(3, key);
            statement.setString(4, payload);
            statement.setObject(5, correlationId);
            statement.setString(6, traceparent);
            statement.executeUpdate();
        }
    }

    private static IdempotencyResult claimIdempotency(Connection connection, String operation, String scopeType,
                                                      UUID scopeInstitutionId, String key, String intentHash,
                                                      String resultJson) throws SQLException {
        if (operation == null || operation.isBlank() || scopeType == null || scopeType.isBlank()
                || ("INSTITUTION".equals(scopeType) && scopeInstitutionId == null)
                || ("GLOBAL_PROVIDER".equals(scopeType) && scopeInstitutionId != null)) {
            throw new InvalidRequestException(PlatformError.INVALID_REQUEST);
        }
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new InvalidRequestException(PlatformError.IDEMPOTENCY_KEY_INVALID);
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into idempotency_records(operation, scope_type, scope_institution_id, idempotency_key, "
                        + "intent_hash, result_json, created_at) values (?, ?, ?, ?, ?, cast(? as jsonb), now()) "
                        + "on conflict do nothing")) {
            statement.setString(1, operation);
            statement.setString(2, scopeType);
            statement.setObject(3, scopeInstitutionId);
            statement.setString(4, key);
            statement.setString(5, intentHash);
            statement.setString(6, resultJson);
            if (statement.executeUpdate() == 1) {
                return null;
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "select intent_hash, result_json::text from idempotency_records where operation = ? "
                        + "and scope_type = ? and scope_institution_id is not distinct from ? and idempotency_key = ?")) {
            statement.setString(1, operation);
            statement.setString(2, scopeType);
            statement.setObject(3, scopeInstitutionId);
            statement.setString(4, key);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE);
                }
                if (!intentHash.equals(resultSet.getString("intent_hash"))) {
                    throw new ConflictException(PlatformError.IDEMPOTENCY_CONFLICT);
                }
                return new IdempotencyResult(resultSet.getString("result_json"));
            }
        }
    }

    private static void requireIdempotencyKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new InvalidRequestException(PlatformError.IDEMPOTENCY_KEY_INVALID);
        }
    }

    String eventPayload(String eventId, Institution institution, Authentication authentication,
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
        event.put("dataschema", TOPOLOGY_EVENT_SCHEMA);
        if (traceparent != null) {
            event.put("traceparent", traceparent);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("institutionId", institution.institutionId().toString());
        data.put("name", institution.name());
        data.put("type", institution.type());
        data.put("awardingInstitutionId", institution.awardingInstitutionId() == null
                ? null : institution.awardingInstitutionId().toString());
        data.put("active", institution.active());
        event.put("data", data);
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e);
        }
    }

    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public void recordDenied(Authentication authentication, String action, String reason, UUID correlationId,
                             String traceparent) {
        AuthorizationService.Principal principal = authorizationService.principal(authentication);
        try (Connection connection = dataSource.getConnection()) {
            insertAudit(connection, authentication, null, action, "DENIED", reason, correlationId, traceparent);
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
    }

    private static void insertAudit(Connection connection, Authentication authentication, UUID targetId, String action,
                                    String outcome, String reason, UUID correlationId, String traceparent) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into audit_records(audit_id, actor_id, actor_issuer, actor_subject, action, target_id, outcome, reason, correlation_id, traceparent, created_at, scope_type) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), 'GLOBAL_PROVIDER')")) {
            statement.setObject(1, UUID.randomUUID());
            statement.setString(2, authentication.getName());
            statement.setString(3, authentication.getAttributes().get("iss").toString());
            statement.setString(4, authentication.getName());
            statement.setString(5, action);
            statement.setObject(6, targetId);
            statement.setString(7, outcome);
            statement.setString(8, reason);
            statement.setObject(9, correlationId);
            statement.setString(10, traceparent);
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
            throw new InvalidRequestException(PlatformError.INVALID_CURSOR);
        }
    }

    static int validateLimit(int requestedLimit) {
        if (requestedLimit < 1 || requestedLimit > MAX_PAGE_SIZE) {
            throw new InvalidRequestException(PlatformError.PAGINATION_INVALID);
        }
        return requestedLimit;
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
            throw new PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e);
        }
    }

    private static String fingerprint(Object... values) {
        StringBuilder canonical = new StringBuilder();
        for (Object value : values) {
            String text = value == null ? null : value.toString();
            if (text == null) {
                canonical.append("-1:");
            } else {
                canonical.append(text.length()).append(':').append(text);
            }
        }
        return sha256(canonical.toString());
    }

    public record CreateResult(Institution institution, boolean duplicate) {
    }

    private record IdempotencyResult(String resultJson) {
    }

    public static final class InvalidRequestException extends PlatformException {
        private static final long serialVersionUID = 1L;

        public InvalidRequestException(PlatformError error) {
            super(error);
        }
    }

    public static final class ConflictException extends PlatformException {
        private static final long serialVersionUID = 1L;

        public ConflictException(PlatformError error) {
            super(error);
        }
    }
}
