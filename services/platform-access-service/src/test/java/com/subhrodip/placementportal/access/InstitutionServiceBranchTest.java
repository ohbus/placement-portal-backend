package com.subhrodip.placementportal.access;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InstitutionServiceBranchTest {
    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final Authentication ADMIN = Authentication.build("synthetic-subject", List.of(), Map.of("iss", "synthetic-issuer"));

    @Test
    void rejectsInvalidCommandsAndKeysBeforeOpeningDatabase() {
        InstitutionService service = service(null, true, true);
        assertError(PlatformError.INVALID_REQUEST, () -> create(service, null, "synthetic-key"));
        for (String name : new String[]{null, " ", "x".repeat(201)}) {
            assertError(PlatformError.INVALID_REQUEST,
                    () -> create(service, new InstitutionCommand(name, "UNIVERSITY", null, "support", "MFA_RECENT"), "synthetic-key"));
        }
        for (String type : new String[]{null, "OTHER"}) {
            assertError(PlatformError.INVALID_REQUEST,
                    () -> create(service, new InstitutionCommand("Synthetic", type, null, "support", "MFA_RECENT"), "synthetic-key"));
        }
        assertError(PlatformError.MFA_REQUIRED,
                () -> create(service, new InstitutionCommand("Synthetic", "COLLEGE", null, "support", null), "synthetic-key"));
        for (String key : new String[]{null, "short", "x".repeat(129)}) {
            assertError(PlatformError.IDEMPOTENCY_KEY_INVALID, () -> create(service, command(null), key));
        }
    }

    @Test
    void failsClosedForInsufficientScopeMfaAndMalformedCursor() {
        assertError(PlatformError.TOPOLOGY_SCOPE_DENIED,
                () -> service(null, false, true).list(ADMIN, 1, null, "support", ID, null));
        assertError(PlatformError.MFA_REQUIRED,
                () -> service(null, true, false).list(ADMIN, 1, null, "support", ID, null));
        assertError(PlatformError.INVALID_CURSOR,
                () -> service(null, true, true).list(ADMIN, 1, "invalid", "support", ID, null));
    }

    @Test
    void paginatesByCursorAndAuditsSuccessfulReads() {
        Database database = new Database();
        database.rows = List.of(row(ID), row(UUID.fromString("00000000-0000-0000-0000-000000000002")));
        InstitutionPage page = service(database, true, true).list(ADMIN, 1, ID.toString(), "support", ID, null);
        assertTrue(page.hasNext());
        assertEquals(ID.toString(), page.nextCursor());
        assertEquals(1, page.items().size());
        assertTrue(database.sql.stream().anyMatch(sql -> sql.contains("where institution_id > ?")));
        assertTrue(database.sql.stream().anyMatch(sql -> sql.contains("insert into audit_records")));
        database.rows = List.of();
        page = service(database, true, true).list(ADMIN, 1, " ", "support", ID, null);
        assertFalse(page.hasNext());
        assertNull(page.nextCursor());
    }

    @Test
    void rejectsMissingInactiveAndNonUniversityAwardingInstitutionsAndRollsBack() {
        for (PlatformError error : List.of(PlatformError.INSTITUTION_NOT_FOUND, PlatformError.INSTITUTION_INACTIVE,
                PlatformError.TOPOLOGY_RELATIONSHIP_INVALID)) {
            Database database = new Database();
            database.rows = error == PlatformError.INSTITUTION_NOT_FOUND ? List.of()
                    : List.of(Map.of("active", error != PlatformError.INSTITUTION_INACTIVE, "type", "COLLEGE"));
            assertError(error, () -> create(service(database, true, true), command(ID), "synthetic-key"));
            assertTrue(database.rolledBack);
            assertFalse(database.committed);
            assertFalse(database.sql.stream().anyMatch(sql -> sql.startsWith("insert into institutions")));
        }
    }

    @Test
    void createsInstitutionWithValidAwardingUniversityAndTrace() throws Exception {
        Database database = new Database();
        database.rows = List.of(Map.of("active", true, "type", "UNIVERSITY"));
        InstitutionService service = service(database, true, true);
        InstitutionService.CreateResult result = create(service, command(ID), "synthetic-key");
        assertFalse(result.duplicate());
        assertEquals(ID, result.institution().awardingInstitutionId());
        assertTrue(database.committed);
        assertFalse(database.rolledBack);
        var event = new ObjectMapper().readTree(service.eventPayload(ID.toString(), result.institution(), ADMIN, ID, ID, "synthetic-trace"));
        assertEquals("synthetic-trace", event.get("traceparent").asText());
        assertEquals(ID.toString(), event.get("data").get("awardingInstitutionId").asText());
    }

    @Test
    void recordsDeniedAccessAndMapsAuditFailure() {
        Database database = new Database();
        service(database, true, true).recordDenied(ADMIN, "topology.institution.create", "support", ID, null);
        assertTrue(database.sql.stream().anyMatch(sql -> sql.startsWith("insert into audit_records")));
        database.failAudit = true;
        assertError(PlatformError.DATABASE_UNAVAILABLE,
                () -> service(database, true, true).recordDenied(ADMIN, "topology.institution.create", "support", ID, null));
        assertError(PlatformError.DATABASE_UNAVAILABLE,
                () -> service(database, true, true).list(ADMIN, 1, null, "support", ID, null));
        assertError(PlatformError.DATABASE_UNAVAILABLE,
                () -> create(service(database, true, true), command(null), "synthetic-key"));
        assertTrue(database.rolledBack);
    }

    @Test
    void mapsSerializationFailuresWithoutOpeningDatabase() {
        ObjectMapper brokenMapper = new ObjectMapper() {
            @Override
            public String writeValueAsString(Object value) throws JsonProcessingException {
                throw new JsonProcessingException("synthetic serialization failure") { };
            }
        };
        InstitutionService service = new InstitutionService(null, brokenMapper, authorization(true, true));
        assertError(PlatformError.UNEXPECTED_INTERNAL_ERROR, () -> create(service, command(null), "synthetic-key"));
        assertError(PlatformError.UNEXPECTED_INTERNAL_ERROR,
                () -> service.eventPayload(ID.toString(), new Institution(ID, "Synthetic", "UNIVERSITY", null, true), ADMIN, ID, ID, null));
    }

    @Test
    void rollsBackWhenDuplicateRecordDisappearsOrCannotBeDecoded() {
        Database missing = new Database();
        missing.claimed = false;
        assertError(PlatformError.DATABASE_UNAVAILABLE, () -> create(service(missing, true, true), command(null), "synthetic-key"));
        assertTrue(missing.rolledBack);
        Database corrupt = new Database();
        corrupt.claimed = false;
        corrupt.rows = List.of(Map.of("result_json", "invalid"));
        assertError(PlatformError.UNEXPECTED_INTERNAL_ERROR, () -> create(service(corrupt, true, true), command(null), "synthetic-key"));
        assertTrue(corrupt.rolledBack);
    }

    private static Map<String, Object> row(UUID id) {
        return Map.of("institution_id", id, "name", "Synthetic", "type", "UNIVERSITY", "active", true);
    }

    private static InstitutionCommand command(UUID awarding) {
        return new InstitutionCommand(" Synthetic ", "COLLEGE", awarding, "support", "MFA_RECENT");
    }

    private static InstitutionService.CreateResult create(InstitutionService service, InstitutionCommand command, String key) {
        return service.create(ADMIN, command, key, ID, ID, null);
    }

    private static void assertError(PlatformError expected, Runnable action) {
        assertEquals(expected, assertThrows(PlatformException.class, action::run).error());
    }

    private static InstitutionService service(Database database, boolean admin, boolean mfa) {
        return new InstitutionService(database == null ? null : database.source(), new ObjectMapper(), authorization(admin, mfa));
    }

    private static AuthorizationService authorization(boolean admin, boolean mfa) {
        return new AuthorizationService(null, "synthetic-test-only") {
            @Override
            public Principal principal(Authentication authentication) {
                return new Principal("synthetic-issuer", "synthetic-subject", admin, mfa);
            }

            @Override
            public void requireGlobalMutation(Authentication authentication, String reason) {
                // Authorization is exercised separately; these tests isolate institution persistence.
            }
        };
    }

    private static final class Database {
        private final List<String> sql = new ArrayList<>();
        private List<Map<String, Object>> rows = List.of();
        private boolean rolledBack;
        private boolean committed;
        private boolean failAudit;
        private boolean claimed = true;
        private String intentHash;

        private DataSource source() {
            return proxy(DataSource.class, (method, arguments) -> {
                if (method.equals("getConnection")) {
                    return proxy(Connection.class, (operation, values) -> switch (operation) {
                        case "prepareStatement" -> statement((String) values[0]);
                        case "commit" -> { committed = true; yield null; }
                        case "rollback" -> { rolledBack = true; yield null; }
                        case "close", "setAutoCommit" -> null;
                        default -> throw new UnsupportedOperationException(operation);
                    });
                }
                throw new UnsupportedOperationException(method);
            });
        }

        private PreparedStatement statement(String query) throws SQLException {
            sql.add(query);
            if (failAudit && query.startsWith("insert into audit_records")) {
                throw new SQLException("synthetic audit unavailable");
            }
            return proxy(PreparedStatement.class, (operation, values) -> {
                if (operation.startsWith("set")) {
                    if (query.startsWith("insert into idempotency_records") && values[0].equals(5)) {
                        intentHash = (String) values[1];
                    }
                    return null;
                }
                return switch (operation) {
                    case "executeUpdate" -> query.startsWith("insert into idempotency_records") && !claimed ? 0 : 1;
                    case "executeQuery" -> {
                        int[] index = {-1};
                        yield proxy(ResultSet.class, (read, fields) -> switch (read) {
                            case "next" -> ++index[0] < rows.size();
                            case "getString", "getObject", "getBoolean" -> fields[0].equals("intent_hash")
                                    ? intentHash : rows.get(index[0]).get(fields[0]);
                            case "close" -> null;
                            default -> throw new UnsupportedOperationException(read);
                        });
                    }
                    case "close" -> null;
                    default -> throw new UnsupportedOperationException(operation);
                };
            });
        }
    }

    private interface Invocation {
        Object call(String method, Object[] arguments) throws SQLException;
    }

    private static <T> T proxy(Class<T> type, Invocation invocation) {
        return type.cast(Proxy.newProxyInstance(InstitutionServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{type}, (proxy, method, arguments) -> invocation.call(method.getName(), arguments)));
    }
}
