package com.subhrodip.placementportal.access;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.GovernedException;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthorizationProjectionListenerTest {
    private static final UUID EVENT_ID = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID INSTITUTION_ID = UUID.fromString("00000000-0000-0000-0000-000000000102");
    private static final UUID CORRELATION_ID = UUID.fromString("00000000-0000-0000-0000-000000000103");
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Test
    void acceptsAndProjectsEachSupportedAuthorizationStream() {
        AuthorizationProjectionListener listener = listener(false);

        assertDoesNotThrow(() -> listener.membershipChanged(event("membership", "{\"principalId\":\""
                + EVENT_ID + "\",\"institutionId\":\"" + INSTITUTION_ID + "\",\"roleId\":\""
                + CORRELATION_ID + "\",\"active\":true}")));
        assertDoesNotThrow(() -> listener.roleChanged(event("role", "{\"roleId\":\"" + EVENT_ID
                + "\",\"name\":\"synthetic-role\",\"active\":true}")));
        assertDoesNotThrow(() -> listener.permissionChanged(event("permission", "{\"permissionId\":\""
                + EVENT_ID + "\",\"capability\":\"topology.read\",\"active\":true}")));
    }

    @Test
    void invalidEventsAreQuarantinedWithoutLeakingPayloadErrors() {
        AuthorizationProjectionListener listener = listener(false);
        String valid = event("membership", "{\"principalId\":\"" + EVENT_ID + "\",\"institutionId\":\""
                + INSTITUTION_ID + "\",\"roleId\":\"" + CORRELATION_ID + "\",\"active\":true}");

        assertDoesNotThrow(() -> listener.membershipChanged(null));
        assertDoesNotThrow(() -> listener.membershipChanged("not-json"));
        assertDoesNotThrow(() -> listener.membershipChanged(valid.replace("\"specversion\":\"1.0\"",
                "\"specversion\":\"2.0\"")));
        assertDoesNotThrow(() -> listener.membershipChanged(valid.replace("\"data\":{",
                "\"data\":{\"unknown\":true,")));
        assertDoesNotThrow(() -> listener.membershipChanged(valid.replace("\"institutionId\":\""
                + INSTITUTION_ID, "\"institutionId\":\"00000000-0000-0000-0000-000000000999")));
    }

    @Test
    void databaseFailureDuringQuarantineIsGovernedAsUnavailable() {
        AuthorizationProjectionListener listener = listener(true);

        GovernedException exception = assertThrows(GovernedException.class,
                () -> listener.permissionChanged("not-json"));
        assertEquals(ErrorCatalog.DATABASE_UNAVAILABLE, exception.definition());
    }

    @Test
    void replayOfMissingEventIsDeniedAndAudited() {
        AuthorizationProjectionListener listener = listener(false);
        Authentication admin = Authentication.build("synthetic-admin", List.of("platform-super-admin"), Map.of(
                "iss", "https://synthetic-issuer", "mfa_assurance", "MFA_RECENT",
                "mfa_assurance_source", "synthetic-test-only"));

        GovernedException exception = assertThrows(GovernedException.class,
                () -> listener.replay(EVENT_ID, admin, "synthetic replay", CORRELATION_ID, TRACEPARENT));
        assertEquals(ErrorCatalog.EVENT_CORRUPT, exception.definition());
    }

    @Test
    void malformedEnvelopeAndDataAreDurablyQuarantinedBeforeProjection() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode valid = (ObjectNode) mapper.readTree(event("membership", "{\"principalId\":\""
                + EVENT_ID + "\",\"institutionId\":\"" + INSTITUTION_ID + "\",\"roleId\":\""
                + CORRELATION_ID + "\",\"active\":true}"));
        List<String> invalid = new ArrayList<>(List.of("", "null", "[]", valid + " {}"));
        for (String field : List.of("specversion", "id", "source", "time", "actorId", "aggregateId",
                "institutionId", "correlationId", "causationId", "type", "subject", "schemaVersion",
                "datacontenttype", "data")) {
            ObjectNode missing = valid.deepCopy();
            missing.remove(field);
            invalid.add(missing.toString());
            for (Object value : new Object[]{null, 17, ""}) {
                ObjectNode malformed = valid.deepCopy();
                malformed.set(field, mapper.valueToTree(value));
                invalid.add(malformed.toString());
            }
        }
        for (String field : List.of("principalId", "institutionId", "roleId", "active")) {
            ObjectNode missing = valid.deepCopy();
            ((ObjectNode) missing.get("data")).remove(field);
            invalid.add(missing.toString());
            for (Object value : new Object[]{null, 17, "invalid"}) {
                ObjectNode malformed = valid.deepCopy();
                ((ObjectNode) malformed.get("data")).set(field, mapper.valueToTree(value));
                invalid.add(malformed.toString());
            }
        }
        invalid.add(valid.deepCopy().put("time", "2026-02-31T00:00:00Z").toString());
        invalid.add(valid.deepCopy().put("traceparent", "malformed").toString());
        invalid.add(valid.deepCopy().put("traceparent", 17).toString());
        for (String payload : invalid) {
            List<String> statements = new ArrayList<>();
            DataSource database = recordingDataSource(statements);
            AuthorizationProjectionListener listener = new AuthorizationProjectionListener(database, mapper,
                    new AuthorizationService(database, "synthetic-test-only"));
            listener.membershipChanged(payload);
            assertEquals(1, statements.size(), payload);
            assertTrue(statements.getFirst().contains("insert into authorization_event_quarantine"), payload);
        }
    }

    @Test
    void acceptsValidProjectionWithoutOptionalTraceparent() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode envelope = (ObjectNode) mapper.readTree(event("role", "{\"roleId\":\"" + EVENT_ID
                + "\",\"name\":\"synthetic-role\",\"active\":false}"));
        envelope.remove("traceparent");
        List<String> statements = new ArrayList<>();
        DataSource database = recordingDataSource(statements);
        AuthorizationProjectionListener listener = new AuthorizationProjectionListener(database, mapper,
                new AuthorizationService(database, "synthetic-test-only"));

        listener.roleChanged(envelope.toString());

        assertTrue(statements.stream().anyMatch(sql -> sql.contains("insert into roles")));
        assertTrue(statements.stream().anyMatch(sql -> sql.contains("insert into authorization_projection_watermarks")));
        assertTrue(statements.stream().noneMatch(sql -> sql.contains("authorization_event_quarantine")));
    }

    private static DataSource recordingDataSource(List<String> statements) {
        return (DataSource) Proxy.newProxyInstance(AuthorizationProjectionListenerTest.class.getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("getConnection")) return defaultValue(method.getReturnType());
                    return Proxy.newProxyInstance(AuthorizationProjectionListenerTest.class.getClassLoader(),
                            new Class<?>[]{Connection.class}, (connection, operation, parameters) -> {
                                if (operation.getName().equals("prepareStatement")) {
                                    String sql = (String) parameters[0];
                                    statements.add(sql);
                                    return statement(sql);
                                }
                                return defaultValue(operation.getReturnType());
                            });
                });
    }

    private static AuthorizationProjectionListener listener(boolean failing) {
        DataSource dataSource = failing ? failingDataSource() : dataSource();
        AuthorizationService authorizationService = new AuthorizationService(dataSource, "synthetic-test-only");
        return new AuthorizationProjectionListener(dataSource, new ObjectMapper(), authorizationService);
    }

    private static String event(String kind, String data) {
        return "{\"specversion\":\"1.0\",\"id\":\"" + EVENT_ID + "\","
                + "\"type\":\"identity." + kind + ".changed\",\"source\":\"synthetic.identity\","
                + "\"time\":\"2026-01-01T00:00:00Z\",\"subject\":\"" + kind + "\","
                + "\"schemaVersion\":\"v1\",\"aggregateId\":\"" + EVENT_ID + "\","
                + "\"institutionId\":\"" + INSTITUTION_ID + "\",\"actorId\":\"synthetic-actor\","
                + "\"correlationId\":\"" + CORRELATION_ID + "\",\"causationId\":\"" + CORRELATION_ID + "\","
                + "\"datacontenttype\":\"application/json\",\"traceparent\":\"" + TRACEPARENT + "\","
                + "\"data\":" + data + "}";
    }

    private static DataSource dataSource() {
        return (DataSource) Proxy.newProxyInstance(AuthorizationProjectionListenerTest.class.getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> method.getName().equals("getConnection")
                        ? connection() : defaultValue(method.getReturnType()));
    }

    private static DataSource failingDataSource() {
        return (DataSource) Proxy.newProxyInstance(AuthorizationProjectionListenerTest.class.getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getConnection")) throw new SQLException("synthetic outage");
                    return defaultValue(method.getReturnType());
                });
    }

    private static Connection connection() {
        return (Connection) Proxy.newProxyInstance(AuthorizationProjectionListenerTest.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> method.getName().equals("prepareStatement")
                        ? statement((String) args[0]) : defaultValue(method.getReturnType()));
    }

    private static PreparedStatement statement(String sql) {
        return (PreparedStatement) Proxy.newProxyInstance(AuthorizationProjectionListenerTest.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
                    if (method.getName().equals("executeUpdate")) return 1;
                    if (method.getName().equals("executeQuery")) {
                        return resultSet(sql);
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static ResultSet resultSet(String sql) {
        return (ResultSet) Proxy.newProxyInstance(AuthorizationProjectionListenerTest.class.getClassLoader(),
                new Class<?>[]{ResultSet.class}, (proxy, method, args) -> {
                    if (method.getName().equals("next")) return false;
                    return defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == char.class) return '\0';
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0F;
        if (type == double.class) return 0D;
        return null;
    }
}
