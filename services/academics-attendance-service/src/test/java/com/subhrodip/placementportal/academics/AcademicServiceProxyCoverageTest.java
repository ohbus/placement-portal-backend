package com.subhrodip.placementportal.academics;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the mutation paths without requiring a second database container. */
class AcademicServiceProxyCoverageTest {
    private static final UUID INSTITUTION = UUID.randomUUID();
    private static final UUID STUDENT = UUID.randomUUID();
    private final Authentication operator = Authentication.build("operator", List.of("institution-operator"),
            Map.of("iss", "issuer", "institution_id", INSTITUTION.toString(), "authorization_projection_fresh", "true"));
    private final Authentication faculty = Authentication.build("faculty", List.of("faculty"),
            Map.of("iss", "issuer", "institution_id", INSTITUTION.toString(), "authorization_projection_fresh", "true"));

    @Test
    void executesAllMutationFamiliesWithScopedJdbc() {
        AcademicService service = new AcademicService(dataSource(), new ObjectMapper().findAndRegisterModules());
        UUID year = service.createYear(operator, new YearCommand(INSTITUTION, "2026-27", LocalDate.of(2026, 8, 1),
                LocalDate.of(2027, 7, 31)), "year-key-1", "setup", UUID.randomUUID()).id();
        UUID term = service.createTerm(operator, new TermCommand(INSTITUTION, year, "Autumn", LocalDate.of(2026, 8, 1),
                LocalDate.of(2026, 12, 31)), "term-key-1", "setup", UUID.randomUUID()).id();
        UUID programme = service.createProgramme(operator, new ProgrammeCommand(INSTITUTION, "BSC", "Computer Science"),
                "programme-key-1", "setup", UUID.randomUUID()).id();
        service.createCurriculum(operator, new CurriculumCommand(INSTITUTION, programme, "v1", true),
                "curriculum-key-1", "setup", UUID.randomUUID());
        UUID course = service.createCourse(operator, new CourseCommand(INSTITUTION, "CS101", "Foundations", 4, List.of()),
                "course-key-1", "setup", UUID.randomUUID()).id();
        UUID offering = service.createOffering(operator, new OfferingCommand(INSTITUTION, term, course, "A", 10, "faculty"),
                "offering-key-1", "setup", UUID.randomUUID()).id();
        service.register(operator, new RegistrationCommand(INSTITUTION, STUDENT, offering), "registration-key-1", "setup",
                UUID.randomUUID());
        UUID session = service.createSession(faculty, new SessionCommand(INSTITUTION, offering, LocalDate.of(2026, 9, 1)),
                "session-key-1", "faculty attendance", UUID.randomUUID()).id();
        AttendanceView marked = service.mark(faculty, new MarkCommand(INSTITUTION, session, STUDENT, "ABSENT"),
                "mark-key-1", "faculty attendance", UUID.randomUUID());
        assertEquals(1, marked.version());
        assertEquals(1, service.shortage(operator, INSTITUTION, STUDENT, "report"));
        AttendanceReport report = service.shortageReport(operator, INSTITUTION, STUDENT, "report",
                new AttendancePolicy(75, 30));
        assertEquals(1, report.totalSessions());
        assertEquals(0, report.attendedSessions());
        assertTrue(report.shortage());
        assertEquals("LOCKED", service.lockSession(operator, INSTITUTION, session, "lock-key-1", "close", UUID.randomUUID()).state());
        assertEquals("PRESENT", service.correct(operator, new CorrectionCommand(INSTITUTION, marked.markId(), "PRESENT", "approved"),
                "correction-key-1", "approved", UUID.randomUUID()).status());
    }

    private static DataSource dataSource() {
        String[] sql = {""};
        ResultSet rows = (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class[]{ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "next" -> !sql[0].contains("where offering_id=? and institution_id=? and student_id=?");
                    case "getString" -> args != null && args.length == 1 && "prerequisites".equals(String.valueOf(args[0])) ? "[]"
                            : args != null && args.length == 1 && args[0] instanceof Integer ? "faculty" : "OPEN";
                    case "getLong" -> sql[0].contains("from attendance_marks m")
                            ? (args != null && args.length == 1 && "attended".equals(String.valueOf(args[0])) ? 0L : 1L) : 0L;
                    case "getInt" -> 1;
                    case "getObject" -> args != null && args.length == 2 ? UUID.randomUUID() : null;
                    case "close" -> null;
                    default -> defaultValue(method.getReturnType());
                });
        PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(), new Class[]{PreparedStatement.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "executeUpdate" -> 1;
                    case "executeQuery" -> rows;
                    case "close" -> null;
                    default -> defaultValue(method.getReturnType());
                });
        Connection connection = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class[]{Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "prepareStatement" -> { sql[0] = args == null || args.length == 0 ? "" : String.valueOf(args[0]); yield statement; }
                    case "setAutoCommit", "commit", "rollback", "close" -> null;
                    default -> defaultValue(method.getReturnType());
                });
        return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class[]{DataSource.class},
                (proxy, method, args) -> "getConnection".equals(method.getName()) ? connection : defaultValue(method.getReturnType()));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0F;
        if (type == double.class) return 0D;
        if (type == char.class) return '\0';
        return null;
    }
}
