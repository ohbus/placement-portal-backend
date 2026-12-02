package com.subhrodip.placementportal.academics;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.lang.reflect.Modifier;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import static org.junit.jupiter.api.Assertions.*;

class AcademicFailurePathsTest {
    private static final UUID ID = UUID.randomUUID();
    private static final Authentication OPERATOR = Authentication.build("faculty", List.of("institution-operator", "faculty"),
            Map.of("iss", "issuer", "institution_id", ID.toString(), "authorization_projection_fresh", "true"));
    private static final LocalDate DATE = LocalDate.of(2026, 9, 1);
    private static final String KEY = "synthetic-key";
    private static final List<Function<AcademicService, Object>> MUTATIONS = List.of(
            s -> s.createYear(OPERATOR, new YearCommand(ID, "year", DATE, DATE.plusYears(1)), KEY, "setup", ID),
            s -> s.createTerm(OPERATOR, new TermCommand(ID, ID, "term", DATE, DATE.plusMonths(1)), KEY, "setup", ID),
            s -> s.createProgramme(OPERATOR, new ProgrammeCommand(ID, "BSC", "Programme"), KEY, "setup", ID),
            s -> s.createCurriculum(OPERATOR, new CurriculumCommand(ID, ID, "v1", false), KEY, "setup", ID),
            s -> s.createCourse(OPERATOR, new CourseCommand(ID, "CS", "Course", 1, null), KEY, "setup", null),
            s -> s.createOffering(OPERATOR, new OfferingCommand(ID, ID, ID, "A", 10, "faculty"), KEY, "setup", ID),
            s -> s.register(OPERATOR, new RegistrationCommand(ID, ID, ID), KEY, "setup", ID),
            s -> s.createSession(OPERATOR, new SessionCommand(ID, ID, DATE), KEY, "setup", ID),
            s -> s.mark(OPERATOR, new MarkCommand(ID, ID, ID, "PRESENT"), KEY, "setup", ID),
            s -> s.correct(OPERATOR, new CorrectionCommand(ID, ID, "PRESENT", "approved"), KEY, null, ID),
            s -> s.lockSession(OPERATOR, ID, ID, KEY, "setup", ID));

    @Test
    void everyMutationReplaysWithoutWritingDomainAuditOrOutbox() {
        for (Function<AcademicService, Object> mutation : MUTATIONS) {
            Jdbc jdbc = new Jdbc();
            Object first = mutation.apply(jdbc.service());
            assertNotNull(first);
            jdbc.replay = true;
            jdbc.sql.clear();
            assertEquals(first, mutation.apply(jdbc.service()));
            assertTrue(jdbc.sql.stream().noneMatch(sql -> sql.startsWith("insert into academic_audit")
                    || sql.startsWith("insert into academic_outbox")));
        }
    }

    @Test
    void failedWritesRollBackAndSurfaceDatabaseFailure() {
        Jdbc jdbc = new Jdbc();
        jdbc.failure = "insert into academic_outbox";
        assertCode("ACADEMIC_DATABASE_UNAVAILABLE", () -> MUTATIONS.get(0).apply(jdbc.service()));
        assertEquals(1, jdbc.rollbacks);
        assertEquals(0, jdbc.commits);
        jdbc.failure = "getConnection";
        assertCode("ACADEMIC_DATABASE_UNAVAILABLE", () -> jdbc.service().shortage(OPERATOR, ID, ID, "report"));
        assertCode("ACADEMIC_DATABASE_UNAVAILABLE", () -> MUTATIONS.get(7).apply(jdbc.service()));
    }

    @Test
    void idempotencyFailsClosedForConflictsMissingPendingAndCorruptResults() {
        for (String result : List.of("conflict", "missing", "{}", "invalid")) {
            Jdbc jdbc = new Jdbc();
            MUTATIONS.get(0).apply(jdbc.service());
            jdbc.replay = true;
            if (result.equals("conflict")) jdbc.intent = "different";
            else if (result.equals("missing")) jdbc.missing = "select intent_hash";
            else jdbc.result = result;
            String expected = switch (result) {
                case "conflict" -> "ACADEMIC_IDEMPOTENCY_CONFLICT";
                case "missing" -> "ACADEMIC_DATABASE_UNAVAILABLE";
                case "{}" -> "ACADEMIC_IDEMPOTENCY_IN_PROGRESS";
                default -> "ACADEMIC_IDEMPOTENCY_CORRUPT";
            };
            assertCode(expected, () -> MUTATIONS.get(0).apply(jdbc.service()));
        }
        Jdbc jdbc = new Jdbc();
        MUTATIONS.get(8).apply(jdbc.service());
        jdbc.replay = true;
        jdbc.result = "invalid";
        assertCode("ACADEMIC_IDEMPOTENCY_CORRUPT", () -> MUTATIONS.get(8).apply(jdbc.service()));
    }

    @Test
    void rejectsUnavailableScopedReferencesBeforeWrites() {
        String[] missing = {"select 1 from academic_years", "select 1 from programmes", "select 1 from terms",
                "select 1 from courses", "select o.capacity", "select 1 from offerings", "select 1 from attendance_sessions",
                "select 1 from registrations r", "insert into attendance_marks", "select status,session_id", "select faculty_subject"};
        int[] operations = {1, 3, 5, 5, 6, 7, 8, 8, 8, 9, 7};
        String[] codes = {"ACADEMIC_REFERENCE_INVALID", "ACADEMIC_REFERENCE_INVALID", "ACADEMIC_REFERENCE_INVALID",
                "ACADEMIC_REFERENCE_INVALID", "REGISTRATION_OFFERING_INVALID", "ATTENDANCE_OFFERING_INVALID",
                "ATTENDANCE_SESSION_LOCKED", "ATTENDANCE_STUDENT_INVALID", "ACADEMIC_DATABASE_UNAVAILABLE",
                "ATTENDANCE_MARK_NOT_FOUND", "ACADEMIC_SCOPE_DENIED"};
        for (int i = 0; i < missing.length; i++) {
            Jdbc jdbc = new Jdbc(); jdbc.missing = missing[i];
            Function<AcademicService, Object> mutation = MUTATIONS.get(operations[i]);
            assertCode(codes[i], () -> mutation.apply(jdbc.service()));
        }
    }

    @Test
    void rejectsRegistrationCapacityDuplicatesAndMalformedPrerequisites() {
        Jdbc closed = new Jdbc(); closed.state = "CLOSED";
        assertCode("REGISTRATION_OFFERING_INVALID", () -> MUTATIONS.get(6).apply(closed.service()));
        Jdbc full = new Jdbc(); full.count = 10;
        assertCode("REGISTRATION_CAPACITY_EXCEEDED", () -> MUTATIONS.get(6).apply(full.service()));
        Jdbc duplicate = new Jdbc(); duplicate.duplicate = true;
        assertCode("REGISTRATION_DUPLICATE", () -> MUTATIONS.get(6).apply(duplicate.service()));
        for (String prerequisites : List.of("invalid", "[\"invalid\"]", "[\"" + ID + "\"]")) {
            Jdbc jdbc = new Jdbc(); jdbc.prerequisites = prerequisites; jdbc.missing = "select 1 from registrations r join offerings";
            assertCode(prerequisites.contains(ID.toString()) ? "REGISTRATION_PREREQUISITE_MISSING" : "ACADEMIC_REFERENCE_INVALID",
                    () -> MUTATIONS.get(6).apply(jdbc.service()));
        }
        Jdbc satisfied = new Jdbc(); satisfied.prerequisites = "[\"" + ID + "\"]";
        assertNotNull(MUTATIONS.get(6).apply(satisfied.service()));
        Jdbc absent = new Jdbc(); absent.prerequisites = null;
        assertNotNull(MUTATIONS.get(6).apply(absent.service()));
    }

    @Test
    void rejectsOfferingForInactiveCurriculum() {
        Jdbc jdbc = new Jdbc();
        jdbc.missing = "select 1 from curricula";
        OfferingCommand offering = new OfferingCommand(ID, ID, ID, ID, "A", 10, "faculty");
        assertCode("ACADEMIC_REFERENCE_INVALID",
                () -> jdbc.service().createOffering(OPERATOR, offering, KEY, "setup", ID));
    }

    @Test
    void controllerRoutesRejectMalformedCorrelationIds() throws Exception {
        AcademicController controller = new AcademicController(new Jdbc().service());
        for (var method : AcademicController.class.getDeclaredMethods()) {
            if (!Modifier.isPublic(method.getModifiers())) continue;
            if (method.getName().equals("shortage")) continue;
            Object[] args = new Object[method.getParameterCount()];
            Class<?>[] types = method.getParameterTypes();
            for (int i = 0; i < args.length; i++) {
                if (types[i] == Authentication.class) args[i] = OPERATOR;
                else if (types[i] == UUID.class) args[i] = ID;
                else if (types[i] == String.class) args[i] = "invalid-correlation";
            }
            var response = (HttpResponse<?>) method.invoke(controller, args);
            assertEquals(HttpStatus.BAD_REQUEST, response.getStatus(), method.getName());
        }
        assertEquals(HttpStatus.OK, controller.shortage(OPERATOR, ID, ID, "report").getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.shortage(null, ID, ID, "report").getStatus());
        assertEquals(HttpStatus.BAD_REQUEST, controller.year(OPERATOR, KEY, "setup", " ", null).getStatus());
        assertEquals(HttpStatus.CREATED, controller.year(OPERATOR, KEY, "setup", ID.toString(),
                new YearCommand(ID, "year", DATE, DATE.plusYears(1))).getStatus());
    }

    @Test
    void validatesEveryRequiredCommandFieldBeforeJdbc() {
        AcademicService service = new AcademicService(null, new ObjectMapper());
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createYear(OPERATOR, null, KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createYear(OPERATOR, new YearCommand(null, "year", DATE, DATE.plusYears(1)), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createYear(OPERATOR, new YearCommand(ID, null, DATE, DATE.plusYears(1)), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createYear(OPERATOR, new YearCommand(ID, "year", null, DATE.plusYears(1)), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createYear(OPERATOR, new YearCommand(ID, "year", DATE, null), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createTerm(OPERATOR, null, KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createTerm(OPERATOR, new TermCommand(null, ID, "term", DATE, DATE.plusMonths(1)), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createTerm(OPERATOR, new TermCommand(ID, null, "term", DATE, DATE.plusMonths(1)), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createTerm(OPERATOR, new TermCommand(ID, ID, null, DATE, DATE.plusMonths(1)), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createTerm(OPERATOR, new TermCommand(ID, ID, "term", null, DATE.plusMonths(1)), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createTerm(OPERATOR, new TermCommand(ID, ID, "term", DATE, null), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createProgramme(OPERATOR, null, KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createProgramme(OPERATOR, new ProgrammeCommand(null, "CS", "Course"), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createProgramme(OPERATOR, new ProgrammeCommand(ID, null, "Course"), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createProgramme(OPERATOR, new ProgrammeCommand(ID, "CS", null), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createCurriculum(OPERATOR, null, KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createCurriculum(OPERATOR, new CurriculumCommand(null, ID, "v1", true), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createCurriculum(OPERATOR, new CurriculumCommand(ID, null, "v1", true), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createCurriculum(OPERATOR, new CurriculumCommand(ID, ID, null, true), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createCourse(OPERATOR, null, KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createCourse(OPERATOR, new CourseCommand(null, "CS", "Course", 1, List.of()), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createCourse(OPERATOR, new CourseCommand(ID, null, "Course", 1, List.of()), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createCourse(OPERATOR, new CourseCommand(ID, "CS", null, 1, List.of()), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createOffering(OPERATOR, null, KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createOffering(OPERATOR, new OfferingCommand(null, ID, ID, "A", 1, "faculty"), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createOffering(OPERATOR, new OfferingCommand(ID, null, ID, "A", 1, "faculty"), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createOffering(OPERATOR, new OfferingCommand(ID, ID, null, "A", 1, "faculty"), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createOffering(OPERATOR, new OfferingCommand(ID, ID, ID, null, 1, "faculty"), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.register(OPERATOR, null, KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.register(OPERATOR, new RegistrationCommand(null, ID, ID), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.register(OPERATOR, new RegistrationCommand(ID, null, ID), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.register(OPERATOR, new RegistrationCommand(ID, ID, null), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createSession(OPERATOR, null, KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createSession(OPERATOR, new SessionCommand(null, ID, DATE), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createSession(OPERATOR, new SessionCommand(ID, null, DATE), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createSession(OPERATOR, new SessionCommand(ID, ID, null), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.mark(OPERATOR, null, KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.mark(OPERATOR, new MarkCommand(null, ID, ID, "PRESENT"), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.mark(OPERATOR, new MarkCommand(ID, null, ID, "PRESENT"), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.mark(OPERATOR, new MarkCommand(ID, ID, null, "PRESENT"), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.correct(OPERATOR, null, KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.correct(OPERATOR, new CorrectionCommand(null, ID, "PRESENT", "reason"), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.correct(OPERATOR, new CorrectionCommand(ID, null, "PRESENT", "reason"), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.correct(OPERATOR, new CorrectionCommand(ID, ID, "PRESENT", null), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createCourse(OPERATOR, new CourseCommand(ID, "CS", "Course", 0, List.of()), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createCourse(OPERATOR, new CourseCommand(ID, "CS", "Course", 101, List.of()), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createOffering(OPERATOR, new OfferingCommand(ID, ID, ID, "A", 0, "faculty"), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.createOffering(OPERATOR, new OfferingCommand(ID, ID, ID, "A", 10001, "faculty"), KEY, "setup", ID));
        assertCode("ACADEMIC_INVALID_REQUEST", () -> service.lockSession(OPERATOR, ID, null, KEY, "setup", ID));
        for (String key : new String[]{null, "short", "x".repeat(129)}) {
            assertCode("ACADEMIC_IDEMPOTENCY_KEY_INVALID", () -> service.createProgramme(OPERATOR, new ProgrammeCommand(ID, "CS", "Course"), key, "setup", ID));
        }
    }

    @Test
    void serializationFailuresRollBackRatherThanPublishing() {
        Jdbc jdbc = new Jdbc();
        ObjectMapper brokenIntent = new ObjectMapper() {
            @Override public byte[] writeValueAsBytes(Object value) throws JsonProcessingException {
                throw new JsonProcessingException("synthetic failure") { };
            }
        };
        assertCode("ACADEMIC_SERIALIZATION_FAILED", () -> MUTATIONS.get(0).apply(new AcademicService(jdbc.source(), brokenIntent)));
        ObjectMapper brokenResult = new ObjectMapper() {
            @Override public String writeValueAsString(Object value) throws JsonProcessingException {
                throw new JsonProcessingException("synthetic failure") { };
            }
        };
        brokenResult.findAndRegisterModules();
        assertCode("ACADEMIC_SERIALIZATION_FAILED", () -> MUTATIONS.get(0).apply(new AcademicService(jdbc.source(), brokenResult)));
        assertEquals(2, jdbc.rollbacks);
        assertEquals(0, jdbc.commits);
    }

    private static void assertCode(String code, Runnable operation) {
        assertEquals(code, assertThrows(AcademicException.class, operation::run).code());
    }

    private static final class Jdbc {
        String failure = "", missing = "", state = "OPEN", prerequisites = "[]", intent, result;
        boolean replay, duplicate;
        long count;
        int commits, rollbacks;
        final List<String> sql = new ArrayList<>();
        AcademicService service() { return new AcademicService(source(), new ObjectMapper().findAndRegisterModules()); }
        DataSource source() {
            return proxy(DataSource.class, (method, args) -> {
                if (method.equals("getConnection")) {
                    if (failure.equals(method)) throw new SQLException("synthetic failure");
                    return proxy(Connection.class, (name, values) -> {
                        if (name.equals("prepareStatement")) return statement((String) values[0]);
                        if (name.equals("commit")) commits++;
                        if (name.equals("rollback")) rollbacks++;
                        return null;
                    });
                }
                return null;
            });
        }
        PreparedStatement statement(String query) {
            sql.add(query);
            Map<Integer, Object> parameters = new HashMap<>();
            return proxy(PreparedStatement.class, (name, args) -> {
                if (name.startsWith("set")) { parameters.put((Integer) args[0], args[1]); return null; }
                if (name.startsWith("execute") && !failure.isEmpty() && query.startsWith(failure)) throw new SQLException("synthetic failure");
                if (name.equals("executeUpdate")) {
                    if (query.startsWith("insert into academic_idempotency")) {
                        if (!replay) intent = (String) parameters.get(4);
                        return replay ? 0 : 1;
                    }
                    if (query.startsWith("update academic_idempotency")) result = (String) parameters.get(1);
                    return 1;
                }
                if (name.equals("executeQuery")) return proxy(ResultSet.class, (getter, values) -> {
                    if (getter.equals("next")) return (missing.isEmpty() || !query.startsWith(missing))
                            && (!query.startsWith("select 1 from registrations where offering_id") || duplicate);
                    if (getter.equals("getString")) {
                        if (query.startsWith("select intent_hash")) return values[0].equals(1) ? intent : result;
                        if (values[0].equals("prerequisites")) return prerequisites;
                        if (values[0] instanceof Integer) return "faculty";
                        return state;
                    }
                    if (getter.equals("getLong")) return count;
                    if (getter.equals("getInt")) return values[0].equals("capacity") ? 10 : 1;
                    if (getter.equals("getObject")) return ID;
                    return null;
                });
                return null;
            });
        }
    }
    @FunctionalInterface private interface Call { Object run(String method, Object[] args) throws SQLException; }
    private static <T> T proxy(Class<T> type, Call call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (object, method, args) -> call.run(method.getName(), args)));
    }
}
