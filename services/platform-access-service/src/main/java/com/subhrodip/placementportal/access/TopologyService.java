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
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Singleton
public class TopologyService {
    private static final int MAX_PAGE_SIZE = 100;
    private static final String TOPOLOGY_EVENT_SCHEMA =
            "https://contracts.placementportal.local/json-schema/v1/topology-event.schema.json";
    private static final Set<String> RELATIONSHIP_TYPES = Set.of(
            "AFFILIATED_WITH", "OPERATING_AUTHORITY", "AWARDING_AUTHORITY");

    private final DataSource dataSource;
    private final ObjectMapper objectMapper;
    private final AuthorizationService authorizationService;

    public TopologyService(DataSource dataSource, ObjectMapper objectMapper,
                           AuthorizationService authorizationService) {
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;
        this.authorizationService = authorizationService;
    }

    @Transactional
    public CampusPage listCampuses(Authentication authentication, UUID institutionId, int requestedLimit,
                                   String cursor, String reason, UUID correlationId, String traceparent) {
        validateScope(institutionId);
        validateLimit(requestedLimit);
        authorizationService.requireInstitutionRead(authentication, institutionId, reason);
        UUID after = parseCursor(cursor);
        String sql = after == null
                ? "select campus_id, institution_id, name, active from campuses where institution_id = ? order by campus_id limit ?"
                : "select campus_id, institution_id, name, active from campuses where institution_id = ? and campus_id > ? order by campus_id limit ?";
        List<Campus> items = new ArrayList<>();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, institutionId);
            if (after == null) {
                statement.setInt(2, requestedLimit + 1);
            } else {
                statement.setObject(2, after);
                statement.setInt(3, requestedLimit + 1);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    items.add(new Campus(resultSet.getObject("campus_id", UUID.class),
                            resultSet.getObject("institution_id", UUID.class),
                            resultSet.getString("name"), resultSet.getBoolean("active")));
                }
            }
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
        recordListAudit(authentication, institutionId, "topology.campus.list", reason, correlationId, traceparent);
        return campusPage(items, requestedLimit);
    }

    @Transactional
    public DepartmentPage listDepartments(Authentication authentication, UUID institutionId, int requestedLimit,
                                         String cursor, String reason, UUID correlationId, String traceparent) {
        validateScope(institutionId);
        validateLimit(requestedLimit);
        authorizationService.requireInstitutionRead(authentication, institutionId, reason);
        UUID after = parseCursor(cursor);
        String sql = after == null
                ? "select department_id, institution_id, campus_id, name, active from departments where institution_id = ? order by department_id limit ?"
                : "select department_id, institution_id, campus_id, name, active from departments where institution_id = ? and department_id > ? order by department_id limit ?";
        List<Department> items = new ArrayList<>();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, institutionId);
            if (after == null) {
                statement.setInt(2, requestedLimit + 1);
            } else {
                statement.setObject(2, after);
                statement.setInt(3, requestedLimit + 1);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    items.add(new Department(resultSet.getObject("department_id", UUID.class),
                            resultSet.getObject("institution_id", UUID.class),
                            resultSet.getObject("campus_id", UUID.class), resultSet.getString("name"),
                            resultSet.getBoolean("active")));
                }
            }
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
        recordListAudit(authentication, institutionId, "topology.department.list", reason, correlationId, traceparent);
        return departmentPage(items, requestedLimit);
    }

    @Transactional
    public RelationshipPage listRelationships(Authentication authentication, UUID institutionId, int requestedLimit,
                                              String cursor, String reason, UUID correlationId, String traceparent) {
        validateScope(institutionId);
        validateLimit(requestedLimit);
        authorizationService.requireInstitutionRead(authentication, institutionId, reason);
        UUID after = parseCursor(cursor);
        String sql = after == null
                ? "select relationship_id, institution_id, related_institution_id, relationship_type, active from institution_relationships where institution_id = ? order by relationship_id limit ?"
                : "select relationship_id, institution_id, related_institution_id, relationship_type, active from institution_relationships where institution_id = ? and relationship_id > ? order by relationship_id limit ?";
        List<AffiliationRelationship> items = new ArrayList<>();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, institutionId);
            if (after == null) {
                statement.setInt(2, requestedLimit + 1);
            } else {
                statement.setObject(2, after);
                statement.setInt(3, requestedLimit + 1);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    items.add(readRelationship(resultSet));
                }
            }
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
        recordListAudit(authentication, institutionId, "topology.relationship.list", reason, correlationId, traceparent);
        return relationshipPage(items, requestedLimit);
    }

    @Transactional
    public CreateCampusResult createCampus(Authentication authentication, CampusCommand command,
                                           String idempotencyKey, UUID correlationId, String traceparent) {
        if (command == null) throw new PlatformException(PlatformError.INVALID_REQUEST);
        validateMfaAssurance(command.mfaAssurance());
        validateScope(command.institutionId());
        validateName(command.name());
        authorizationService.requireInstitutionMutation(authentication, command.institutionId(), command.reason());
        requireIdempotencyKey(idempotencyKey);
        UUID campusId = UUID.randomUUID();
        Campus campus = new Campus(campusId, command.institutionId(), command.name().trim(), command.active());
        String intentHash = fingerprint(command.institutionId(), campus.name(), campus.active(),
                command.reason(), command.mfaAssurance());
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                IdempotencyClaim claim = claimIdempotency(connection, "topology.campus.create",
                        command.institutionId(), idempotencyKey, intentHash);
                if (!claim.claimed()) {
                    connection.commit();
                    return new CreateCampusResult(readJson(claim.resultJson(), Campus.class), true);
                }
                requireActiveInstitution(connection, command.institutionId());
                insertCampus(connection, campus);
                String eventId = UUID.randomUUID().toString();
                insertOutbox(connection, eventId, "topology.campus.v1", campusId.toString(),
                        eventPayload(eventId, "topology.campus.created", "campus", campusId,
                                campus.institutionId(), authentication, correlationId, traceparent,
                                Map.of("campusId", campusId.toString(), "institutionId", campus.institutionId().toString(),
                                        "name", campus.name(), "active", campus.active())));
                insertAudit(connection, authentication, campus.institutionId(), campusId,
                        "topology.campus.create", "SUCCESS", command.reason(), correlationId, traceparent);
                completeIdempotency(connection, "topology.campus.create", command.institutionId(),
                        idempotencyKey, writeJson(campus));
                connection.commit();
                return new CreateCampusResult(campus, false);
            } catch (SQLException e) {
                connection.rollback();
                throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
            } catch (RuntimeException e) {
                connection.rollback();
                if (e instanceof PlatformException platformException) throw platformException;
                throw new PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e);
            }
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
    }

    @Transactional
    public CreateDepartmentResult createDepartment(Authentication authentication, DepartmentCommand command,
                                                   String idempotencyKey, UUID correlationId, String traceparent) {
        if (command == null) throw new PlatformException(PlatformError.INVALID_REQUEST);
        validateMfaAssurance(command.mfaAssurance());
        validateScope(command.institutionId());
        validateName(command.name());
        authorizationService.requireInstitutionMutation(authentication, command.institutionId(), command.reason());
        requireIdempotencyKey(idempotencyKey);
        UUID departmentId = UUID.randomUUID();
        Department department = new Department(departmentId, command.institutionId(), command.campusId(),
                command.name().trim(), command.active());
        String intentHash = fingerprint(command.institutionId(), command.campusId(), department.name(),
                department.active(), command.reason(), command.mfaAssurance());
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                IdempotencyClaim claim = claimIdempotency(connection, "topology.department.create",
                        command.institutionId(), idempotencyKey, intentHash);
                if (!claim.claimed()) {
                    connection.commit();
                    return new CreateDepartmentResult(readJson(claim.resultJson(), Department.class), true);
                }
                requireActiveInstitution(connection, command.institutionId());
                requireCampusScope(connection, command.institutionId(), command.campusId());
                insertDepartment(connection, department);
                String eventId = UUID.randomUUID().toString();
                Map<String, Object> departmentData = new LinkedHashMap<>();
                departmentData.put("departmentId", departmentId.toString());
                departmentData.put("institutionId", department.institutionId().toString());
                departmentData.put("name", department.name());
                departmentData.put("active", department.active());
                departmentData.put("campusId", department.campusId() == null
                        ? null : department.campusId().toString());
                insertOutbox(connection, eventId, "topology.department.v1", departmentId.toString(),
                        eventPayload(eventId, "topology.department.created", "department", departmentId,
                                department.institutionId(), authentication, correlationId, traceparent,
                                departmentData));
                insertAudit(connection, authentication, department.institutionId(), departmentId,
                        "topology.department.create", "SUCCESS", command.reason(), correlationId, traceparent);
                completeIdempotency(connection, "topology.department.create", command.institutionId(),
                        idempotencyKey, writeJson(department));
                connection.commit();
                return new CreateDepartmentResult(department, false);
            } catch (SQLException e) {
                connection.rollback();
                throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
            } catch (RuntimeException e) {
                connection.rollback();
                if (e instanceof PlatformException platformException) throw platformException;
                throw new PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e);
            }
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
    }

    @Transactional
    public CreateRelationshipResult createRelationship(Authentication authentication, RelationshipCommand command,
                                                       String idempotencyKey, UUID correlationId, String traceparent) {
        if (command == null) throw new PlatformException(PlatformError.INVALID_REQUEST);
        validateMfaAssurance(command.mfaAssurance());
        validateScope(command.institutionId());
        validateScope(command.relatedInstitutionId());
        if (command.institutionId().equals(command.relatedInstitutionId())
                || command.relationshipType() == null || !RELATIONSHIP_TYPES.contains(command.relationshipType())) {
            throw new PlatformException(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID);
        }
        authorizationService.requireRelationshipMutation(authentication, command.institutionId(),
                command.relatedInstitutionId(), command.reason());
        requireIdempotencyKey(idempotencyKey);
        UUID relationshipId = UUID.randomUUID();
        AffiliationRelationship relationship = new AffiliationRelationship(relationshipId, command.institutionId(),
                command.relatedInstitutionId(), command.relationshipType(), command.active());
        String intentHash = fingerprint(command.institutionId(), command.relatedInstitutionId(),
                command.relationshipType(), command.active(), command.reason(), command.mfaAssurance());
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                IdempotencyClaim claim = claimIdempotency(connection, "topology.relationship.create",
                        command.institutionId(), idempotencyKey, intentHash);
                if (!claim.claimed()) {
                    connection.commit();
                    return new CreateRelationshipResult(readJson(claim.resultJson(), AffiliationRelationship.class), true);
                }
                validateRelationship(connection, relationship);
                insertRelationship(connection, relationship);
                String eventId = UUID.randomUUID().toString();
                insertOutbox(connection, eventId, "topology.relationship.v1", relationshipId.toString(),
                        eventPayload(eventId, "topology.relationship.created", "institution-relationship", relationshipId,
                                relationship.institutionId(), authentication, correlationId, traceparent,
                                Map.of("relationshipId", relationshipId.toString(),
                                        "institutionId", relationship.institutionId().toString(),
                                        "relatedInstitutionId", relationship.relatedInstitutionId().toString(),
                                        "relationshipType", relationship.relationshipType(), "active", relationship.active())));
                insertAudit(connection, authentication, relationship.institutionId(), relationshipId,
                        "topology.relationship.create", "SUCCESS", command.reason(), correlationId, traceparent);
                completeIdempotency(connection, "topology.relationship.create", command.institutionId(),
                        idempotencyKey, writeJson(relationship));
                connection.commit();
                return new CreateRelationshipResult(relationship, false);
            } catch (SQLException e) {
                connection.rollback();
                throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
            } catch (RuntimeException e) {
                connection.rollback();
                if (e instanceof PlatformException platformException) throw platformException;
                throw new PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e);
            }
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
    }

    @Transactional(Transactional.TxType.REQUIRES_NEW)
    public void recordDenied(Authentication authentication, String action, UUID institutionId, String reason,
                             UUID correlationId, String traceparent) {
        try (Connection connection = dataSource.getConnection()) {
            insertAudit(connection, authentication, institutionId, null, action, "DENIED", reason, correlationId, traceparent);
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
    }

    private void recordListAudit(Authentication authentication, UUID institutionId, String action, String reason,
                                 UUID correlationId, String traceparent) {
        try (Connection connection = dataSource.getConnection()) {
            insertAudit(connection, authentication, institutionId, null, action, "SUCCESS", reason,
                    correlationId, traceparent);
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
    }

    private static void validateScope(UUID institutionId) {
        if (institutionId == null) throw new PlatformException(PlatformError.INVALID_REQUEST);
    }

    static void validateMfaAssurance(String mfaAssurance) {
        if (!TopologyCommandBoundary.hasRecentMfa(mfaAssurance)) {
            throw new PlatformException(PlatformError.MFA_REQUIRED);
        }
    }

    private static void validateName(String name) {
        if (name == null || name.isBlank() || name.length() > 200) {
            throw new PlatformException(PlatformError.INVALID_REQUEST);
        }
    }

    private static void validateLimit(int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) throw new PlatformException(PlatformError.PAGINATION_INVALID);
    }

    private static void requireIdempotencyKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new PlatformException(PlatformError.IDEMPOTENCY_KEY_INVALID);
        }
    }

    private static UUID parseCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) return null;
        try {
            return UUID.fromString(cursor);
        } catch (IllegalArgumentException e) {
            throw new PlatformException(PlatformError.INVALID_CURSOR);
        }
    }

    private static void requireActiveInstitution(Connection connection, UUID institutionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("select active from institutions where institution_id = ?")) {
            statement.setObject(1, institutionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) throw new PlatformException(PlatformError.INSTITUTION_NOT_FOUND);
                if (!resultSet.getBoolean("active")) throw new PlatformException(PlatformError.INSTITUTION_INACTIVE);
            }
        }
    }

    private static void requireCampusScope(Connection connection, UUID institutionId, UUID campusId) throws SQLException {
        if (campusId == null) return;
        try (PreparedStatement statement = connection.prepareStatement(
                "select active from campuses where campus_id = ? and institution_id = ?")) {
            statement.setObject(1, campusId);
            statement.setObject(2, institutionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) throw new PlatformException(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID);
                if (!resultSet.getBoolean("active")) throw new PlatformException(PlatformError.INSTITUTION_INACTIVE);
            }
        }
    }

    private static void validateRelationship(Connection connection, AffiliationRelationship relationship) throws SQLException {
        String sql = "select institution_id, type, active from institutions where institution_id in (?, ?)";
        Map<UUID, String> types = new LinkedHashMap<>();
        Map<UUID, Boolean> active = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, relationship.institutionId());
            statement.setObject(2, relationship.relatedInstitutionId());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    UUID id = resultSet.getObject("institution_id", UUID.class);
                    types.put(id, resultSet.getString("type"));
                    active.put(id, resultSet.getBoolean("active"));
                }
            }
        }
        if (types.size() != 2) throw new PlatformException(PlatformError.INSTITUTION_NOT_FOUND);
        if (!active.get(relationship.institutionId()) || !active.get(relationship.relatedInstitutionId())) {
            throw new PlatformException(PlatformError.INSTITUTION_INACTIVE);
        }
        String sourceType = types.get(relationship.institutionId());
        String targetType = types.get(relationship.relatedInstitutionId());
        if ("AFFILIATED_WITH".equals(relationship.relationshipType())
                && !("COLLEGE".equals(sourceType) && "UNIVERSITY".equals(targetType))) {
            throw new PlatformException(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID);
        }
        if (("OPERATING_AUTHORITY".equals(relationship.relationshipType())
                || "AWARDING_AUTHORITY".equals(relationship.relationshipType()))
                && !("UNIVERSITY".equals(targetType) || "COLLEGE".equals(targetType))) {
            throw new PlatformException(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID);
        }
    }

    private static void insertCampus(Connection connection, Campus campus) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into campuses(campus_id, institution_id, name, active, created_at) values (?, ?, ?, ?, now())")) {
            statement.setObject(1, campus.campusId());
            statement.setObject(2, campus.institutionId());
            statement.setString(3, campus.name());
            statement.setBoolean(4, campus.active());
            statement.executeUpdate();
        }
    }

    private static void insertDepartment(Connection connection, Department department) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into departments(department_id, institution_id, campus_id, name, active, created_at) values (?, ?, ?, ?, ?, now())")) {
            statement.setObject(1, department.departmentId());
            statement.setObject(2, department.institutionId());
            statement.setObject(3, department.campusId());
            statement.setString(4, department.name());
            statement.setBoolean(5, department.active());
            statement.executeUpdate();
        }
    }

    private static void insertRelationship(Connection connection, AffiliationRelationship relationship) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into institution_relationships(relationship_id, institution_id, related_institution_id, relationship_type, active, created_at) values (?, ?, ?, ?, ?, now())")) {
            statement.setObject(1, relationship.relationshipId());
            statement.setObject(2, relationship.institutionId());
            statement.setObject(3, relationship.relatedInstitutionId());
            statement.setString(4, relationship.relationshipType());
            statement.setBoolean(5, relationship.active());
            statement.executeUpdate();
        }
    }

    private static void insertOutbox(Connection connection, String eventId, String topic, String key, String payload)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into outbox_events(event_id, topic, event_key, payload, attempts, available_at,
                    correlation_id, traceparent, retryable, max_attempts, retry_status)
                values (?, ?, ?, cast(? as jsonb), 0, now(), ?, ?, true, 5, 'PENDING')
                """)) {
            statement.setObject(1, UUID.fromString(eventId));
            statement.setString(2, topic);
            statement.setString(3, key);
            statement.setString(4, payload);
            try {
                Map<?, ?> envelope = new ObjectMapper().readValue(payload, Map.class);
                statement.setObject(5, UUID.fromString(envelope.get("correlationId").toString()));
            } catch (Exception e) {
                statement.setObject(5, null);
            }
            try {
                Map<?, ?> envelope = new ObjectMapper().readValue(payload, Map.class);
                statement.setString(6, envelope.get("traceparent") == null ? null : envelope.get("traceparent").toString());
            } catch (Exception e) {
                statement.setString(6, null);
            }
            statement.executeUpdate();
        }
    }

    private static void insertAudit(Connection connection, Authentication authentication, UUID institutionId,
                                    UUID targetId, String action, String outcome, String reason,
                                    UUID correlationId, String traceparent) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into audit_records(audit_id, actor_id, actor_issuer, actor_subject, action, target_id, outcome, reason,
                    correlation_id, traceparent, created_at, scope_type, scope_institution_id)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), 'INSTITUTION', ?)
                """)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setString(2, authentication.getName());
            statement.setString(3, authentication.getAttributes().get("iss").toString());
            statement.setString(4, authentication.getName());
            statement.setString(5, action);
            statement.setObject(6, targetId);
            statement.setString(7, outcome);
            statement.setString(8, reason == null ? null : reason.substring(0, Math.min(500, reason.length())));
            statement.setObject(9, correlationId);
            statement.setString(10, traceparent);
            statement.setObject(11, institutionId);
            statement.executeUpdate();
        }
    }

    String eventPayload(String eventId, String type, String subject, UUID aggregateId, UUID institutionId,
                        Authentication authentication, UUID correlationId, String traceparent,
                        Map<String, Object> data) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("specversion", "1.0");
        event.put("id", eventId);
        event.put("type", type);
        event.put("source", "platform-access-service");
        event.put("time", Instant.now().toString());
        event.put("subject", subject);
        event.put("schemaVersion", "v1");
        event.put("aggregateId", aggregateId.toString());
        event.put("institutionId", institutionId.toString());
        event.put("actorId", authentication.getName());
        event.put("correlationId", correlationId.toString());
        event.put("causationId", correlationId.toString());
        event.put("datacontenttype", "application/json");
        event.put("dataschema", TOPOLOGY_EVENT_SCHEMA);
        if (traceparent != null && !traceparent.isBlank()) event.put("traceparent", traceparent);
        event.put("data", data);
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e);
        }
    }

    private static IdempotencyClaim claimIdempotency(Connection connection, String operation, UUID institutionId,
                                                     String key, String intentHash) throws SQLException {
        if (operation == null || operation.isBlank() || institutionId == null) {
            throw new PlatformException(PlatformError.INVALID_REQUEST);
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into idempotency_records(operation, scope_type, scope_institution_id, idempotency_key,
                    intent_hash, result_json, created_at)
                values (?, 'INSTITUTION', ?, ?, ?, '{}'::jsonb, now())
                on conflict do nothing
                """)) {
            statement.setString(1, operation);
            statement.setObject(2, institutionId);
            statement.setString(3, key);
            statement.setString(4, intentHash);
            if (statement.executeUpdate() == 1) {
                return new IdempotencyClaim(true, null);
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "select intent_hash, result_json::text from idempotency_records where operation = ? "
                        + "and scope_type = 'INSTITUTION' and scope_institution_id = ? and idempotency_key = ?")) {
            statement.setString(1, operation);
            statement.setObject(2, institutionId);
            statement.setString(3, key);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE);
                }
                if (!intentHash.equals(resultSet.getString("intent_hash"))) {
                    throw new PlatformException(PlatformError.IDEMPOTENCY_CONFLICT);
                }
                return new IdempotencyClaim(false, resultSet.getString("result_json"));
            }
        }
    }

    private static void completeIdempotency(Connection connection, String operation, UUID institutionId,
                                            String key, String resultJson)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "update idempotency_records set result_json = cast(? as jsonb) where operation = ? "
                        + "and scope_type = 'INSTITUTION' and scope_institution_id = ? and idempotency_key = ?")) {
            statement.setString(1, resultJson);
            statement.setString(2, operation);
            statement.setObject(3, institutionId);
            statement.setString(4, key);
            if (statement.executeUpdate() != 1) {
                throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE);
            }
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e);
        }
    }

    private <T> T readJson(String value, Class<T> type) {
        try {
            return objectMapper.readValue(value, type);
        } catch (JsonProcessingException e) {
            throw new PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e);
        }
    }

    private static CampusPage campusPage(List<Campus> items, int limit) {
        boolean hasNext = items.size() > limit;
        if (hasNext) items = new ArrayList<>(items.subList(0, limit));
        return new CampusPage(items, limit, hasNext ? items.get(items.size() - 1).campusId().toString() : null, hasNext);
    }

    private static DepartmentPage departmentPage(List<Department> items, int limit) {
        boolean hasNext = items.size() > limit;
        if (hasNext) items = new ArrayList<>(items.subList(0, limit));
        return new DepartmentPage(items, limit, hasNext ? items.get(items.size() - 1).departmentId().toString() : null, hasNext);
    }

    private static RelationshipPage relationshipPage(List<AffiliationRelationship> items, int limit) {
        boolean hasNext = items.size() > limit;
        if (hasNext) items = new ArrayList<>(items.subList(0, limit));
        return new RelationshipPage(items, limit, hasNext ? items.get(items.size() - 1).relationshipId().toString() : null, hasNext);
    }

    private static AffiliationRelationship readRelationship(ResultSet resultSet) throws SQLException {
        return new AffiliationRelationship(resultSet.getObject("relationship_id", UUID.class),
                resultSet.getObject("institution_id", UUID.class),
                resultSet.getObject("related_institution_id", UUID.class),
                resultSet.getString("relationship_type"), resultSet.getBoolean("active"));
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

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(64);
            for (byte item : digest) result.append(String.format("%02x", item));
            return result.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new PlatformException(PlatformError.UNEXPECTED_INTERNAL_ERROR, e);
        }
    }

    public record CreateCampusResult(Campus campus, boolean duplicate) { }
    public record CreateDepartmentResult(Department department, boolean duplicate) { }
    public record CreateRelationshipResult(AffiliationRelationship relationship, boolean duplicate) { }
    private record IdempotencyClaim(boolean claimed, String resultJson) { }
}
