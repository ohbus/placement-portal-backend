package com.subhrodip.placementportal.academics

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

class AcademicValidationTest {
    @Test
    fun rejectsMalformedAcademicCommandsBeforeDatabaseAccess() {
        assertThrows(AcademicException::class.java) {
            SERVICE.createYear(FACULTY, YearCommand(INSTITUTION, "", LocalDate.now(), LocalDate.now()), "year-key", null, null)
        }
        assertThrows(AcademicException::class.java) {
            SERVICE.createTerm(FACULTY, TermCommand(INSTITUTION, UUID.randomUUID(), "term", LocalDate.now(), LocalDate.now()), "term-key", null, null)
        }
        assertThrows(AcademicException::class.java) {
            SERVICE.createProgramme(FACULTY, ProgrammeCommand(INSTITUTION, "", "programme"), "programme-key", null, null)
        }
        assertThrows(AcademicException::class.java) {
            SERVICE.createCurriculum(FACULTY, CurriculumCommand(INSTITUTION, UUID.randomUUID(), "", true), "curriculum-key", null, null)
        }
        assertThrows(AcademicException::class.java) {
            SERVICE.createCourse(FACULTY, CourseCommand(INSTITUTION, "CS", "Course", 0.0, emptyList()), "course-key", null, null)
        }
        assertThrows(AcademicException::class.java) {
            SERVICE.createOffering(FACULTY, OfferingCommand(INSTITUTION, null, UUID.randomUUID(), "A", 1, null), "offering-key", null, null)
        }
        assertThrows(AcademicException::class.java) {
            SERVICE.register(FACULTY, RegistrationCommand(INSTITUTION, null, UUID.randomUUID()), "registration-key", null, null)
        }
        assertThrows(AcademicException::class.java) {
            SERVICE.createSession(FACULTY, SessionCommand(INSTITUTION, null, LocalDate.now()), "session-key", null, null)
        }
        assertThrows(AcademicException::class.java) {
            SERVICE.mark(FACULTY, MarkCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), "UNKNOWN"), "mark-key", null, null)
        }
        assertThrows(AcademicException::class.java) {
            SERVICE.correct(FACULTY, CorrectionCommand(INSTITUTION, UUID.randomUUID(), "PRESENT", ""), "correction-key", null, null)
        }
        assertThrows(AcademicException::class.java) { SERVICE.lockSession(FACULTY, null, null, "lock-key", null, null) }
    }

    @Test
    fun rejectsNullAttendanceStatusBeforeDatabaseAccess() {
        val mark = assertThrows(AcademicException::class.java) {
            SERVICE.mark(FACULTY, MarkCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), null), "mark-key", null, null)
        }
        assertEquals("ACADEMIC_INVALID_REQUEST", mark.code())
        val correction = assertThrows(AcademicException::class.java) {
            SERVICE.correct(FACULTY, CorrectionCommand(INSTITUTION, UUID.randomUUID(), null, "approved"), "correction-key", null, null)
        }
        assertEquals("ACADEMIC_INVALID_REQUEST", correction.code())
    }

    @Test
    fun rejectsBadAuthorizationContexts() {
        val role = assertThrows(AcademicException::class.java) {
            SERVICE.createCourse(Authentication.build("student", listOf("student"), emptyMap()), CourseCommand(INSTITUTION, "CS", "Course", 3.0, emptyList()), "course-key", null, null)
        }
        assertEquals("ACADEMIC_ACCESS_DENIED", role.code())
        val reason = assertThrows(AcademicException::class.java) {
            SERVICE.createCourse(
                Authentication.build("operator", listOf("institution-operator"), mapOf("iss" to "issuer", "institution_id" to INSTITUTION.toString(), "authorization_projection_fresh" to "true")),
                CourseCommand(INSTITUTION, "CS", "Course", 3.0, emptyList()),
                "course-key",
                null,
                null,
            )
        }
        assertEquals("ACADEMIC_REASON_REQUIRED", reason.code())
    }

    @Test
    fun controllerMapsValidationFailureToProblemResponse() {
        val controller = AcademicController(SERVICE)
        val response = controller.course(FACULTY, "course-key", null, null, CourseCommand(INSTITUTION, "", "Course", 3.0, emptyList()))
        assertEquals(HttpStatus.BAD_REQUEST, response.status)
    }

    @Test
    fun controllerRejectsMissingOrInvalidBoundedAttendancePolicy() {
        val controller = AcademicController(SERVICE)
        val missing = controller.shortageReport(FACULTY, UUID.randomUUID(), INSTITUTION, "report", null, 30)
        assertEquals(HttpStatus.BAD_REQUEST, missing.status)
        val invalid = controller.shortageReport(FACULTY, UUID.randomUUID(), INSTITUTION, "report", 101, 30)
        assertEquals(HttpStatus.BAD_REQUEST, invalid.status)
    }

    companion object {
        private val INSTITUTION = UUID.randomUUID()
        private val FACULTY = Authentication.build(
            "faculty",
            listOf("faculty"),
            mapOf("iss" to "issuer", "institution_id" to INSTITUTION.toString(), "authorization_projection_fresh" to "true"),
        )
        private val SERVICE = AcademicService(null, ObjectMapper())
    }
}
