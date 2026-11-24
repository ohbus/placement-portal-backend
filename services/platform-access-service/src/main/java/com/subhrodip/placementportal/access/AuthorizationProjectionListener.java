package com.subhrodip.placementportal.access;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.subhrodip.placementportal.errors.GovernedException;
import com.subhrodip.placementportal.errors.ErrorCatalog;
import io.micronaut.configuration.kafka.annotation.KafkaListener;
import io.micronaut.configuration.kafka.annotation.OffsetReset;
import io.micronaut.configuration.kafka.annotation.Topic;
import jakarta.transaction.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

@KafkaListener(groupId = "platform-access-authorization", offsetReset = OffsetReset.EARLIEST)
public class AuthorizationProjectionListener {
    private static final String CONSUMER = "platform-access-authorization";

    private final DataSource dataSource;
    private final ObjectMapper objectMapper;

    public AuthorizationProjectionListener(DataSource dataSource, ObjectMapper objectMapper) {
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;
    }

    @Topic("identity.membership.v1")
    @Transactional
    public void membershipChanged(String payload) {
        project(payload, "membership");
    }

    @Topic("identity.role.v1")
    @Transactional
    public void roleChanged(String payload) {
        project(payload, "role");
    }

    @Topic("identity.permission.v1")
    @Transactional
    public void permissionChanged(String payload) {
        project(payload, "permission");
    }

    private void project(String payload, String kind) {
        try {
            JsonNode envelope = objectMapper.readTree(payload);
            UUID eventId = UUID.fromString(envelope.path("id").asText());
            JsonNode data = envelope.path("data");
            try (Connection connection = dataSource.getConnection()) {
                connection.setAutoCommit(false);
                if (!claim(connection, eventId)) {
                    connection.commit();
                    return;
                }
                switch (kind) {
                    case "membership" -> applyMembership(connection, data);
                    case "role" -> applyRole(connection, data);
                    case "permission" -> applyPermission(connection, data);
                    default -> throw new GovernedException(ErrorCatalog.EVENT_CORRUPT);
                }
                updateWatermark(connection, eventId, kind);
                connection.commit();
            }
        } catch (SQLException e) {
            throw new GovernedException(ErrorCatalog.DATABASE_UNAVAILABLE, e);
        } catch (GovernedException e) {
            throw e;
        } catch (Exception e) {
            throw new GovernedException(ErrorCatalog.EVENT_CORRUPT, e);
        }
    }

    private static boolean claim(Connection connection, UUID eventId) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into inbox_events(event_id, consumer, processed_at, retry_status) values (?, ?, ?, 'PROCESSED') "
                        + "on conflict (event_id, consumer) do nothing")) {
            statement.setObject(1, eventId);
            statement.setString(2, CONSUMER);
            statement.setTimestamp(3, Timestamp.from(Instant.now()));
            return statement.executeUpdate() == 1;
        }
    }

    private static void updateWatermark(Connection connection, UUID eventId, String stream) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into authorization_projection_watermarks(consumer, stream, last_event_id, updated_at)
                values (?, ?, ?, now())
                on conflict (consumer, stream) do update set last_event_id = excluded.last_event_id,
                    updated_at = excluded.updated_at
                """)) {
            statement.setString(1, CONSUMER);
            statement.setString(2, stream);
            statement.setObject(3, eventId);
            statement.executeUpdate();
        }
    }

    private static void applyMembership(Connection connection, JsonNode data) throws Exception {
        UUID principalId = UUID.fromString(data.path("principalId").asText());
        UUID institutionId = UUID.fromString(data.path("institutionId").asText());
        UUID roleId = UUID.fromString(data.path("roleId").asText());
        boolean active = data.path("active").asBoolean(true);
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into memberships(membership_id, principal_id, institution_id, role_id, active, created_at)
                values (?, ?, ?, ?, ?, now())
                on conflict (principal_id, institution_id, role_id) do update set active = excluded.active
                """)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, principalId);
            statement.setObject(3, institutionId);
            statement.setObject(4, roleId);
            statement.setBoolean(5, active);
            statement.executeUpdate();
        }
    }

    private static void applyRole(Connection connection, JsonNode data) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into roles(role_id, name, active) values (?, ?, ?)
                on conflict (role_id) do update set name = excluded.name, active = excluded.active
                """)) {
            statement.setObject(1, UUID.fromString(data.path("roleId").asText()));
            statement.setString(2, data.path("name").asText());
            statement.setBoolean(3, data.path("active").asBoolean(true));
            statement.executeUpdate();
        }
    }

    private static void applyPermission(Connection connection, JsonNode data) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("""
                insert into permissions(permission_id, capability, active) values (?, ?, ?)
                on conflict (permission_id) do update set capability = excluded.capability, active = excluded.active
                """)) {
            statement.setObject(1, UUID.fromString(data.path("permissionId").asText()));
            statement.setString(2, data.path("capability").asText());
            statement.setBoolean(3, data.path("active").asBoolean(true));
            statement.executeUpdate();
        }
    }
}
