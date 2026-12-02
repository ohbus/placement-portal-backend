package com.subhrodip.placementportal.academics;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micronaut.http.HttpStatus;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AcademicValidationTest {
    private static final UUID INSTITUTION = UUID.randomUUID();
    private static final Authentication FACULTY = Authentication.build("faculty", List.of("faculty"),
            Map.of("iss", "issuer", "institution_id", INSTITUTION.toString(), "authorization_projection_fresh", "true"));
    private static final AcademicService SERVICE = new AcademicService(null, new ObjectMapper());

    @Test
    void rejectsMalformedAcademicCommandsBeforeDatabaseAccess() {
        assertThrows(AcademicException.class, () -> SERVICE.createYear(FACULTY,
                new YearCommand(INSTITUTION, "", LocalDate.now(), LocalDate.now()), "year-key", null, null));
        assertThrows(AcademicException.class, () -> SERVICE.createTerm(FACULTY,
                new TermCommand(INSTITUTION, UUID.randomUUID(), "term", LocalDate.now(), LocalDate.now()), "term-key", null, null));
        assertThrows(AcademicException.class, () -> SERVICE.createProgramme(FACULTY,
                new ProgrammeCommand(INSTITUTION, "", "programme"), "programme-key", null, null));
        assertThrows(AcademicException.class, () -> SERVICE.createCurriculum(FACULTY,
                new CurriculumCommand(INSTITUTION, UUID.randomUUID(), "", true), "curriculum-key", null, null));
        assertThrows(AcademicException.class, () -> SERVICE.createCourse(FACULTY,
                new CourseCommand(INSTITUTION, "CS", "Course", 0, List.of()), "course-key", null, null));
        assertThrows(AcademicException.class, () -> SERVICE.createOffering(FACULTY,
                new OfferingCommand(INSTITUTION, null, UUID.randomUUID(), "A", 1, null), "offering-key", null, null));
        assertThrows(AcademicException.class, () -> SERVICE.register(FACULTY,
                new RegistrationCommand(INSTITUTION, null, UUID.randomUUID()), "registration-key", null, null));
        assertThrows(AcademicException.class, () -> SERVICE.createSession(FACULTY,
                new SessionCommand(INSTITUTION, null, LocalDate.now()), "session-key", null, null));
        assertThrows(AcademicException.class, () -> SERVICE.mark(FACULTY,
                new MarkCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), "UNKNOWN"), "mark-key", null, null));
        assertThrows(AcademicException.class, () -> SERVICE.correct(FACULTY,
                new CorrectionCommand(INSTITUTION, UUID.randomUUID(), "PRESENT", ""), "correction-key", null, null));
        assertThrows(AcademicException.class, () -> SERVICE.lockSession(FACULTY, null, null, "lock-key", null, null));
    }

    @Test
    void rejectsNullAttendanceStatusBeforeDatabaseAccess() {
        AcademicException mark = assertThrows(AcademicException.class, () -> SERVICE.mark(FACULTY,
                new MarkCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), null), "mark-key", null, null));
        assertEquals("ACADEMIC_INVALID_REQUEST", mark.code());
        AcademicException correction = assertThrows(AcademicException.class, () -> SERVICE.correct(FACULTY,
                new CorrectionCommand(INSTITUTION, UUID.randomUUID(), null, "approved"), "correction-key", null, null));
        assertEquals("ACADEMIC_INVALID_REQUEST", correction.code());
    }

    @Test
    void rejectsBadAuthorizationContexts() {
        AcademicException role = assertThrows(AcademicException.class, () ->
                SERVICE.createCourse(Authentication.build("student", List.of("student"), Map.of()),
                        new CourseCommand(INSTITUTION, "CS", "Course", 3, List.of()), "course-key", null, null));
        assertEquals("ACADEMIC_ACCESS_DENIED", role.code());
        AcademicException reason = assertThrows(AcademicException.class, () ->
                SERVICE.createCourse(Authentication.build("operator", List.of("institution-operator"), Map.of(
                        "iss", "issuer", "institution_id", INSTITUTION.toString(), "authorization_projection_fresh", "true")),
                        new CourseCommand(INSTITUTION, "CS", "Course", 3, List.of()), "course-key", null, null));
        assertEquals("ACADEMIC_REASON_REQUIRED", reason.code());
    }

    @Test
    void controllerMapsValidationFailureToProblemResponse() {
        AcademicController controller = new AcademicController(SERVICE);
        var response = controller.course(FACULTY, "course-key", null, null,
                new CourseCommand(INSTITUTION, "", "Course", 3, List.of()));
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatus());
    }

    @Test
    void controllerRejectsMissingOrInvalidBoundedAttendancePolicy() {
        AcademicController controller = new AcademicController(SERVICE);
        var missing = controller.shortageReport(FACULTY, UUID.randomUUID(), INSTITUTION, "report", null, 30);
        assertEquals(HttpStatus.BAD_REQUEST, missing.getStatus());
        var invalid = controller.shortageReport(FACULTY, UUID.randomUUID(), INSTITUTION, "report", 101, 30);
        assertEquals(HttpStatus.BAD_REQUEST, invalid.getStatus());
    }
}
