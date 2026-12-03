package com.subhrodip.placementportal.academics;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.security.authentication.Authentication;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class AcademicServiceIntegrationTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID STUDENT = UUID.fromString("00000000-0000-0000-0000-000000000201");
    private static final UUID SECOND_STUDENT = UUID.fromString("00000000-0000-0000-0000-000000000202");
    private PostgreSQLContainer<?> postgres;
    private AcademicService service;

    @BeforeEach
    void startDatabase() {
        assumeTrue("true".equalsIgnoreCase(System.getProperty("TESTCONTAINERS_ENABLED", System.getenv("TESTCONTAINERS_ENABLED"))),
                "set TESTCONTAINERS_ENABLED=true to run Docker-backed integration coverage");
        postgres = new PostgreSQLContainer<>("postgres:16-alpine");
        postgres.start();
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setURL(postgres.getJdbcUrl());
        dataSource.setUser(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        service = new AcademicService(dataSource, new ObjectMapper().findAndRegisterModules());
    }

    @AfterEach
    void stopDatabase() {
        if (postgres != null) postgres.stop();
    }

    @Test
    void academicAndAttendanceJourneyIsScopedIdempotentAndLockable() throws Exception {
        AcademicResult year = service.createYear(operator(), new YearCommand(INSTITUTION, "2026-27",
                LocalDate.of(2026, 8, 1), LocalDate.of(2027, 7, 31)), "year-key-1", "setup", UUID.randomUUID());
        AcademicResult duplicateYear = service.createYear(operator(), new YearCommand(INSTITUTION, "2026-27",
                LocalDate.of(2026, 8, 1), LocalDate.of(2027, 7, 31)), "year-key-1", "setup", UUID.randomUUID());
        assertEquals(year.id(), duplicateYear.id());
        AcademicResult term = service.createTerm(operator(), new TermCommand(INSTITUTION, year.id(), "Autumn",
                LocalDate.of(2026, 8, 1), LocalDate.of(2026, 12, 31)), "term-key-1", "setup", UUID.randomUUID());
        AcademicResult programme = service.createProgramme(operator(), new ProgrammeCommand(INSTITUTION, "BSC", "Computer Science"),
                "programme-key-1", "setup", UUID.randomUUID());
        AcademicResult curriculum = service.createCurriculum(operator(), new CurriculumCommand(INSTITUTION, programme.id(), "v1", true),
                "curriculum-key-1", "setup", UUID.randomUUID());
        AcademicResult course = service.createCourse(operator(), new CourseCommand(INSTITUTION, "CS101", "Foundations", 4,
                List.of()), "course-key-1", "setup", UUID.randomUUID());
        AcademicResult offering = service.createOffering(operator(), new OfferingCommand(INSTITUTION, term.id(), course.id(),
                curriculum.id(), "A", 1, "faculty"), "offering-key-1", "setup", UUID.randomUUID());
        AcademicResult registration = service.register(operator(), new RegistrationCommand(INSTITUTION, STUDENT, offering.id()),
                "registration-key-1", "setup", UUID.randomUUID());
        assertEquals("ACTIVE", registration.state());
        UUID rejectedCorrelation = UUID.randomUUID();
        AcademicException capacity = assertThrows(AcademicException.class,
                () -> service.register(operator(), new RegistrationCommand(INSTITUTION, SECOND_STUDENT, offering.id()),
                        "registration-capacity-key", "capacity-check", rejectedCorrelation));
        assertEquals("REGISTRATION_CAPACITY_EXCEEDED", capacity.code());
        try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             var query = connection.prepareStatement("select outcome, correlation_id from academic_audit where operation=? and target_id=? and correlation_id=?")) {
            query.setString(1, "academic.registration.create");
            query.setObject(2, offering.id());
            query.setObject(3, rejectedCorrelation);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("REJECTED", rows.getString("outcome"));
                assertEquals(rejectedCorrelation, rows.getObject("correlation_id", UUID.class));
            }
        }
        try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             var update = connection.prepareStatement("update faculty_assignments set active=false where offering_id=?")) {
            update.setObject(1, offering.id());
            update.executeUpdate();
        }
        AcademicException inactiveFaculty = assertThrows(AcademicException.class, () -> service.createSession(faculty(),
                new SessionCommand(INSTITUTION, offering.id(), LocalDate.of(2026, 9, 1)), "inactive-faculty-key", null,
                UUID.randomUUID()));
        assertEquals("ACADEMIC_SCOPE_DENIED", inactiveFaculty.code());
        try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             var update = connection.prepareStatement("update faculty_assignments set active=true where offering_id=?")) {
            update.setObject(1, offering.id());
            update.executeUpdate();
        }
        AcademicException outsideTerm = assertThrows(AcademicException.class, () -> service.createSession(faculty(),
                new SessionCommand(INSTITUTION, offering.id(), LocalDate.of(2028, 1, 1)), "session-outside-term", null,
                UUID.randomUUID()));
        assertEquals("ATTENDANCE_CONTEXT_INVALID", outsideTerm.code());
        AcademicResult session = service.createSession(faculty(), new SessionCommand(INSTITUTION, offering.id(),
                LocalDate.of(2026, 9, 1)), "session-key-1", null, UUID.randomUUID());
        AttendanceView mark = service.mark(faculty(), new MarkCommand(INSTITUTION, session.id(), STUDENT, "ABSENT"),
                "mark-key-1", null, UUID.randomUUID());
        assertEquals(1, mark.version());
        assertEquals(1, service.shortage(operator(), INSTITUTION, STUDENT, "report"));
        AcademicException openCorrection = assertThrows(AcademicException.class, () -> service.correct(operator(),
                new CorrectionCommand(INSTITUTION, mark.markId(), "PRESENT", "approved"),
                "correction-open-key", "approved", UUID.randomUUID()));
        assertEquals("ATTENDANCE_SESSION_LOCKED", openCorrection.code());
        assertEquals(1, service.shortage(operator(), INSTITUTION, STUDENT, "report"));
        service.lockSession(operator(), INSTITUTION, session.id(), "lock-key-1", "close", UUID.randomUUID());
        assertThrows(AcademicException.class, () -> service.mark(faculty(), new MarkCommand(INSTITUTION, session.id(), STUDENT, "PRESENT"),
                "mark-key-2", null, UUID.randomUUID()));
        AttendanceView corrected = service.correct(operator(),
                new CorrectionCommand(INSTITUTION, mark.markId(), "PRESENT", "approved"),
                "correction-key-1", "approved", UUID.randomUUID());
        assertEquals(2, corrected.version());
        assertEquals(0, service.shortage(operator(), INSTITUTION, STUDENT, "report"));
    }

    private static Authentication operator() {
        return Authentication.build("operator", List.of("institution-operator"), Map.of("iss", "issuer",
                "institution_id", INSTITUTION.toString(), "authorization_projection_fresh", "true"));
    }

    private static Authentication faculty() {
        return Authentication.build("faculty", List.of("faculty"), Map.of("iss", "issuer",
                "institution_id", INSTITUTION.toString(), "authorization_projection_fresh", "true"));
    }
}
