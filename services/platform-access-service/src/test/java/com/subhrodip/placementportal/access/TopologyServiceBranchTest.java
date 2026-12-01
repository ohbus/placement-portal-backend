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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TopologyServiceBranchTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID RELATED = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID CORRELATION = UUID.fromString("00000000-0000-0000-0000-000000000010");
    private static final Authentication ACTOR = Authentication.build("synthetic-admin", List.of(), Map.of("iss", "synthetic-issuer"));
    private static final String REASON = "synthetic topology test";
    private static final String KEY = "synthetic-key";

    @Test
    void paginatesAllScopedCollectionsAndAuditsEachRead() {
        Database db = new Database();
        TopologyService service = service(db);
        db.rows = List.of(row(INSTITUTION), row(RELATED));
        CampusPage campuses = service.listCampuses(ACTOR, INSTITUTION, 1, null, REASON, CORRELATION, null);
        DepartmentPage departments = service.listDepartments(ACTOR, INSTITUTION, 1, " ", REASON, CORRELATION, null);
        RelationshipPage relationships = service.listRelationships(ACTOR, INSTITUTION, 1, null, REASON, CORRELATION, null);
        assertEquals(1, campuses.items().size());
        assertEquals(INSTITUTION.toString(), campuses.nextCursor());
        assertTrue(campuses.hasNext());
        assertEquals(INSTITUTION.toString(), departments.nextCursor());
        assertTrue(departments.hasNext());
        assertEquals(INSTITUTION.toString(), relationships.nextCursor());
        assertTrue(relationships.hasNext());
        assertEquals(3, db.auditCount);

        db.rows = List.of(row(RELATED));
        CampusPage lastCampus = service.listCampuses(ACTOR, INSTITUTION, 1, INSTITUTION.toString(), REASON, CORRELATION, null);
        DepartmentPage lastDepartment = service.listDepartments(ACTOR, INSTITUTION, 1, INSTITUTION.toString(), REASON, CORRELATION, null);
        RelationshipPage lastRelationship = service.listRelationships(ACTOR, INSTITUTION, 1, INSTITUTION.toString(), REASON, CORRELATION, null);
        assertFalse(lastCampus.hasNext());
        assertNull(lastCampus.nextCursor());
        assertEquals(RELATED, lastCampus.items().getFirst().campusId());
        assertFalse(lastDepartment.hasNext());
        assertNull(lastDepartment.nextCursor());
        assertEquals(RELATED, lastDepartment.items().getFirst().departmentId());
        assertFalse(lastRelationship.hasNext());
        assertNull(lastRelationship.nextCursor());
        assertEquals(RELATED, lastRelationship.items().getFirst().relationshipId());
        assertEquals(INSTITUTION, db.lastListParameters.get(1));
        assertEquals(INSTITUTION, db.lastListParameters.get(2));
        assertEquals(2, db.lastListParameters.get(3));
    }

    @Test
    void rejectsMalformedInputsBeforeDatabaseWork() {
        Database db = new Database();
        TopologyService service = service(db);
        for (int limit : new int[]{0, 101}) {
            error(PlatformError.PAGINATION_INVALID, () -> service.listCampuses(ACTOR, INSTITUTION, limit, null, REASON, CORRELATION, null));
            error(PlatformError.PAGINATION_INVALID, () -> service.listDepartments(ACTOR, INSTITUTION, limit, null, REASON, CORRELATION, null));
            error(PlatformError.PAGINATION_INVALID, () -> service.listRelationships(ACTOR, INSTITUTION, limit, null, REASON, CORRELATION, null));
        }
        error(PlatformError.INVALID_REQUEST, () -> service.listCampuses(ACTOR, null, 1, null, REASON, CORRELATION, null));
        error(PlatformError.INVALID_CURSOR, () -> service.listDepartments(ACTOR, INSTITUTION, 1, "bad", REASON, CORRELATION, null));
        error(PlatformError.INVALID_REQUEST, () -> service.createCampus(ACTOR, null, KEY, CORRELATION, null));
        error(PlatformError.INVALID_REQUEST, () -> service.createDepartment(ACTOR, null, KEY, CORRELATION, null));
        error(PlatformError.INVALID_REQUEST, () -> service.createRelationship(ACTOR, null, KEY, CORRELATION, null));
        for (String name : new String[]{null, " ", "x".repeat(201)}) {
            error(PlatformError.INVALID_REQUEST, () -> service.createCampus(ACTOR, campus(name), KEY, CORRELATION, null));
        }
        for (String key : new String[]{null, "short", "x".repeat(129)}) {
            error(PlatformError.IDEMPOTENCY_KEY_INVALID, () -> service.createCampus(ACTOR, campus("Synthetic"), key, CORRELATION, null));
        }
        for (String type : new String[]{null, "INVALID"}) {
            error(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID, () -> service.createRelationship(ACTOR, relationship(type), KEY, CORRELATION, null));
        }
        error(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID, () -> service.createRelationship(ACTOR,
                new RelationshipCommand(INSTITUTION, INSTITUTION, "AFFILIATED_WITH", true, REASON, "MFA_RECENT"), KEY, CORRELATION, null));
        assertEquals(0, db.connections);
    }

    @Test
    void commitsMutationAuditOutboxAndReplayWithoutDuplicatingWrites() {
        for (String kind : List.of("campus", "department", "relationship")) {
            Database db = new Database();
            TopologyService service = service(db);
            Object first = create(service, kind);
            assertFalse(duplicate(first));
            assertEquals(1, db.commits);
            assertEquals(1, db.auditCount);
            assertEquals(1, db.outboxCount);
            assertEquals(1, db.mutationCount);
            Object replay = create(service, kind);
            assertTrue(duplicate(replay));
            assertEquals(firstResult(first), firstResult(replay));
            assertEquals(2, db.commits);
            assertEquals(1, db.mutationCount);
        }
    }

    @Test
    void departmentAllowsOptionalCampusAndChecksProvidedCampusScope() {
        Database db = new Database();
        TopologyService service = service(db);
        var result = service.createDepartment(ACTOR, department(null), KEY, CORRELATION, " ");
        assertNull(result.department().campusId());
        assertEquals("Synthetic Department", result.department().name());
        assertEquals(0, db.campusLookups);
        db = new Database();
        db.campusPresent = false;
        TopologyService missingCampus = service(db);
        error(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID, () -> missingCampus.createDepartment(ACTOR, department(RELATED), KEY, CORRELATION, null));
        assertEquals(1, db.rollbacks);
        db = new Database();
        db.campusActive = false;
        TopologyService inactiveCampus = service(db);
        error(PlatformError.INSTITUTION_INACTIVE, () -> inactiveCampus.createDepartment(ACTOR, department(RELATED), KEY, CORRELATION, null));
        assertEquals(1, db.rollbacks);
    }

    @Test
    void rejectsMissingInactiveAndInvalidRelationshipAuthoritiesAtomically() {
        for (String kind : List.of("campus", "department", "relationship")) {
            for (boolean missing : new boolean[]{true, false}) {
                Database db = new Database();
                db.institutionPresent = !missing;
                db.institutionActive = false;
                error(missing ? PlatformError.INSTITUTION_NOT_FOUND : PlatformError.INSTITUTION_INACTIVE,
                        () -> create(service(db), kind));
                assertEquals(1, db.rollbacks);
                assertEquals(0, db.mutationCount);
            }
        }
        for (String type : List.of("AFFILIATED_WITH", "OPERATING_AUTHORITY", "AWARDING_AUTHORITY")) {
            Database db = new Database();
            db.targetType = "OTHER";
            error(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID, () -> service(db).createRelationship(ACTOR, relationship(type), KEY, CORRELATION, null));
            assertEquals(1, db.rollbacks);
        }
        Database db = new Database();
        db.sourceType = "UNIVERSITY";
        error(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID, () -> service(db).createRelationship(ACTOR, relationship("AFFILIATED_WITH"), KEY, CORRELATION, null));
        for (String type : List.of("OPERATING_AUTHORITY", "AWARDING_AUTHORITY")) {
            for (String target : List.of("UNIVERSITY", "COLLEGE")) {
                Database valid = new Database();
                valid.targetType = target;
                assertFalse(service(valid).createRelationship(ACTOR, relationship(type), KEY, CORRELATION, null).duplicate());
            }
        }
    }

    @Test
    void rollsBackIdempotencyConflictsMissingClaimsAndIncompleteResults() {
        for (String kind : List.of("campus", "department", "relationship")) {
            Database conflict = new Database();
            create(service(conflict), kind);
            conflict.hash = "different intent";
            error(PlatformError.IDEMPOTENCY_CONFLICT, () -> create(service(conflict), kind));
            assertEquals(1, conflict.rollbacks);
            Database missing = new Database();
            missing.claimed = true;
            error(PlatformError.DATABASE_UNAVAILABLE, () -> create(service(missing), kind));
            assertEquals(1, missing.rollbacks);
            Database incomplete = new Database();
            incomplete.completeCount = 0;
            error(PlatformError.DATABASE_UNAVAILABLE, () -> create(service(incomplete), kind));
            assertEquals(1, incomplete.rollbacks);
            Database invalidJson = new Database();
            create(service(invalidJson), kind);
            invalidJson.resultJson = "{";
            error(PlatformError.UNEXPECTED_INTERNAL_ERROR, () -> create(service(invalidJson), kind));
        }
    }

    @Test
    void translatesDatabaseAndUnexpectedMutationFailuresAndFailsClosedOnAudit() {
        for (String kind : List.of("campus", "department", "relationship")) {
            Database sqlFailure = new Database();
            sqlFailure.failure = new SQLException("synthetic");
            error(PlatformError.DATABASE_UNAVAILABLE, () -> create(service(sqlFailure), kind));
            assertEquals(1, sqlFailure.rollbacks);
            Database runtimeFailure = new Database();
            runtimeFailure.failure = new IllegalStateException("synthetic");
            error(PlatformError.UNEXPECTED_INTERNAL_ERROR, () -> create(service(runtimeFailure), kind));
            assertEquals(1, runtimeFailure.rollbacks);
            Database unavailable = new Database();
            unavailable.connectionFailure = true;
            error(PlatformError.DATABASE_UNAVAILABLE, () -> create(service(unavailable), kind));
        }
        Database unavailable = new Database();
        unavailable.connectionFailure = true;
        TopologyService service = service(unavailable);
        error(PlatformError.DATABASE_UNAVAILABLE, () -> service.listDepartments(ACTOR, INSTITUTION, 1, null, REASON, CORRELATION, null));
        error(PlatformError.DATABASE_UNAVAILABLE, () -> service.listRelationships(ACTOR, INSTITUTION, 1, null, REASON, CORRELATION, null));
        PlatformException denied = assertThrows(PlatformException.class, () -> service.recordDenied(ACTOR, "synthetic", INSTITUTION, null, CORRELATION, null));
        assertEquals(PlatformError.DATABASE_UNAVAILABLE, denied.error());
        Database auditFailure = new Database();
        auditFailure.failAudit = true;
        error(PlatformError.DATABASE_UNAVAILABLE, () -> service(auditFailure).listCampuses(ACTOR, INSTITUTION, 1, null, REASON, CORRELATION, null));
        Database audit = new Database();
        service(audit).recordDenied(ACTOR, "synthetic", INSTITUTION, null, CORRELATION, null);
        service(audit).recordDenied(ACTOR, "synthetic", INSTITUTION, "x".repeat(501), CORRELATION, null);
        assertEquals(500, audit.auditReason.length());
    }

    @Test
    void eventSerializationFailureUsesGovernedInternalError() {
        ObjectMapper broken = new ObjectMapper() {
            @Override
            public String writeValueAsString(Object value) throws JsonProcessingException {
                throw new JsonProcessingException("synthetic") { };
            }
        };
        TopologyService service = new TopologyService(null, broken, null);
        error(PlatformError.UNEXPECTED_INTERNAL_ERROR, () -> service.eventPayload("synthetic", "synthetic", "synthetic", INSTITUTION, INSTITUTION, ACTOR, CORRELATION, null, Map.of()));
    }

    private static TopologyService service(Database db) {
        AuthorizationService authorized = new AuthorizationService(null, "synthetic") {
            @Override
            public void requireInstitutionRead(Authentication authentication, UUID institutionId, String reason) { }
            @Override
            public void requireInstitutionMutation(Authentication authentication, UUID institutionId, String reason) { }
            @Override
            public void requireRelationshipMutation(Authentication authentication, UUID institutionId, UUID relatedInstitutionId, String reason) { }
        };
        return new TopologyService(db.source(), new ObjectMapper(), authorized);
    }

    private static CampusCommand campus(String name) {
        return new CampusCommand(INSTITUTION, name, true, REASON, "MFA_RECENT");
    }

    private static DepartmentCommand department(UUID campus) {
        return new DepartmentCommand(INSTITUTION, campus, " Synthetic Department ", true, REASON, "MFA_RECENT");
    }

    private static RelationshipCommand relationship(String type) {
        return new RelationshipCommand(INSTITUTION, RELATED, type, true, REASON, "MFA_RECENT");
    }

    private static Object create(TopologyService service, String kind) {
        return switch (kind) {
            case "campus" -> service.createCampus(ACTOR, campus(" Synthetic Campus "), KEY, CORRELATION, "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
            case "department" -> service.createDepartment(ACTOR, department(RELATED), KEY, CORRELATION, null);
            default -> service.createRelationship(ACTOR, relationship("AFFILIATED_WITH"), KEY, CORRELATION, null);
        };
    }

    private static boolean duplicate(Object value) {
        if (value instanceof TopologyService.CreateCampusResult result) return result.duplicate();
        if (value instanceof TopologyService.CreateDepartmentResult result) return result.duplicate();
        return ((TopologyService.CreateRelationshipResult) value).duplicate();
    }

    private static Object firstResult(Object value) {
        if (value instanceof TopologyService.CreateCampusResult result) return result.campus();
        if (value instanceof TopologyService.CreateDepartmentResult result) return result.department();
        return ((TopologyService.CreateRelationshipResult) value).relationship();
    }

    private static void error(PlatformError expected, Supplier<?> action) {
        assertEquals(expected, assertThrows(PlatformException.class, action::get).error());
    }

    private static Map<String, Object> row(UUID id) {
        return Map.of("campus_id", id, "department_id", id, "relationship_id", id, "institution_id", INSTITUTION,
                "related_institution_id", RELATED, "name", "Synthetic", "active", true, "relationship_type", "AFFILIATED_WITH");
    }

    private static final class Database {
        List<Map<String, Object>> rows = List.of();
        final Map<Integer, Object> lastListParameters = new HashMap<>();
        int connections;
        int commits;
        int rollbacks;
        int mutationCount;
        int auditCount;
        int outboxCount;
        int campusLookups;
        int completeCount = 1;
        boolean claimed;
        boolean institutionPresent = true;
        boolean institutionActive = true;
        boolean campusPresent = true;
        boolean campusActive = true;
        boolean connectionFailure;
        boolean failAudit;
        String sourceType = "COLLEGE";
        String targetType = "UNIVERSITY";
        String hash;
        String resultJson;
        String auditReason;
        Exception failure;

        DataSource source() {
            return proxy(DataSource.class, (method, args) -> {
                if (!method.equals("getConnection")) throw new UnsupportedOperationException(method);
                connections++;
                if (connectionFailure) throw new SQLException("synthetic");
                return proxy(Connection.class, (operation, values) -> switch (operation) {
                    case "prepareStatement" -> statement((String) values[0]);
                    case "commit" -> { commits++; yield null; }
                    case "rollback" -> { rollbacks++; yield null; }
                    case "close", "setAutoCommit" -> null;
                    default -> throw new UnsupportedOperationException(operation);
                });
            });
        }

        PreparedStatement statement(String sql) {
            Map<Integer, Object> parameters = new HashMap<>();
            return proxy(PreparedStatement.class, (method, args) -> {
                if (method.startsWith("set")) { parameters.put((Integer) args[0], args[1]); return null; }
                if (method.equals("close")) return null;
                if (method.equals("executeUpdate")) {
                    if (sql.startsWith("insert into idempotency_records")) {
                        if (failure != null) throw failure;
                        if (claimed) return 0;
                        claimed = true;
                        hash = (String) parameters.get(4);
                    } else if (sql.startsWith("update idempotency_records")) {
                        resultJson = (String) parameters.get(1);
                        return completeCount;
                    } else if (sql.contains("insert into audit_records")) {
                        if (failAudit) throw new SQLException("synthetic");
                        auditCount++;
                        auditReason = (String) parameters.get(8);
                    } else if (sql.contains("insert into outbox_events")) outboxCount++;
                    else mutationCount++;
                    return 1;
                }
                if (method.equals("executeQuery")) {
                    List<Map<String, Object>> result;
                    if (sql.startsWith("select intent_hash")) {
                        result = resultJson == null ? List.of() : List.of(Map.of("intent_hash", hash, "result_json", resultJson));
                    } else if (sql.startsWith("select active from institutions")) {
                        result = institutionPresent ? List.of(Map.of("active", institutionActive)) : List.of();
                    } else if (sql.startsWith("select active from campuses")) {
                        campusLookups++;
                        result = campusPresent ? List.of(Map.of("active", campusActive)) : List.of();
                    } else if (sql.startsWith("select institution_id, type")) {
                        result = institutionPresent ? List.of(Map.of("institution_id", INSTITUTION, "type", sourceType, "active", institutionActive), Map.of("institution_id", RELATED, "type", targetType, "active", institutionActive)) : List.of();
                    } else {
                        lastListParameters.clear();
                        lastListParameters.putAll(parameters);
                        result = rows;
                    }
                    return results(result);
                }
                throw new UnsupportedOperationException(method);
            });
        }

        ResultSet results(List<Map<String, Object>> rows) {
            int[] index = {-1};
            return proxy(ResultSet.class, (method, args) -> switch (method) {
                case "next" -> ++index[0] < rows.size();
                case "getObject", "getString", "getBoolean" -> rows.get(index[0]).get((String) args[0]);
                case "close" -> null;
                default -> throw new UnsupportedOperationException(method);
            });
        }
    }

    private interface Invocation { Object call(String method, Object[] args) throws Throwable; }

    private static <T> T proxy(Class<T> type, Invocation invocation) {
        return type.cast(Proxy.newProxyInstance(TopologyServiceBranchTest.class.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> invocation.call(method.getName(), args)));
    }
}
