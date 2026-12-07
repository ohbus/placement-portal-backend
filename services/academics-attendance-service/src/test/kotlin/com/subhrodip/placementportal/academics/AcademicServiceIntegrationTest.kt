package com.subhrodip.placementportal.academics

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.security.authentication.Authentication
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.containers.PostgreSQLContainer
import java.sql.DriverManager
import java.time.LocalDate
import java.util.UUID

class AcademicServiceIntegrationTest {
    private var postgres: PostgreSQLContainer<*>? = null
    private lateinit var service: AcademicService

    @BeforeEach
    fun startDatabase() {
        assumeTrue(
            "true".equals(System.getProperty("TESTCONTAINERS_ENABLED", System.getenv("TESTCONTAINERS_ENABLED")), ignoreCase = true),
            "set TESTCONTAINERS_ENABLED=true to run Docker-backed integration coverage",
        )
        val container = PostgreSQLContainer("postgres:16-alpine")
        container.start()
        postgres = container
        Flyway.configure().dataSource(container.jdbcUrl, container.username, container.password)
            .locations("classpath:db/migration").load().migrate()
        val dataSource = PGSimpleDataSource()
        dataSource.setURL(container.jdbcUrl)
        dataSource.user = container.username
        dataSource.password = container.password
        service = AcademicService(dataSource, ObjectMapper().findAndRegisterModules())
    }

    @AfterEach
    fun stopDatabase() {
        postgres?.stop()
    }

    @Test
    fun academicAndAttendanceJourneyIsScopedIdempotentAndLockable() {
        val db = postgres!!
        val year = service.createYear(operator(), YearCommand(INSTITUTION, "2026-27", LocalDate.of(2026, 8, 1), LocalDate.of(2027, 7, 31)), "year-key-1", "setup", UUID.randomUUID())
        val duplicateYear = service.createYear(operator(), YearCommand(INSTITUTION, "2026-27", LocalDate.of(2026, 8, 1), LocalDate.of(2027, 7, 31)), "year-key-1", "setup", UUID.randomUUID())
        assertEquals(year.id(), duplicateYear.id())
        val term = service.createTerm(operator(), TermCommand(INSTITUTION, year.id(), "Autumn", LocalDate.of(2026, 8, 1), LocalDate.of(2026, 12, 31)), "term-key-1", "setup", UUID.randomUUID())
        val programme = service.createProgramme(operator(), ProgrammeCommand(INSTITUTION, "BSC", "Computer Science"), "programme-key-1", "setup", UUID.randomUUID())
        val curriculum = service.createCurriculum(operator(), CurriculumCommand(INSTITUTION, programme.id(), "v1", true), "curriculum-key-1", "setup", UUID.randomUUID())
        val course = service.createCourse(operator(), CourseCommand(INSTITUTION, "CS101", "Foundations", 4.0, emptyList()), "course-key-1", "setup", UUID.randomUUID())
        val offering = service.createOffering(operator(), OfferingCommand(INSTITUTION, term.id(), course.id(), curriculum.id(), "A", 1, "faculty"), "offering-key-1", "setup", UUID.randomUUID())
        val registration = service.register(operator(), RegistrationCommand(INSTITUTION, STUDENT, offering.id()), "registration-key-1", "setup", UUID.randomUUID())
        assertEquals("ACTIVE", registration.state())
        val rejectedCorrelation = UUID.randomUUID()
        val capacity = assertThrows(AcademicException::class.java) {
            service.register(operator(), RegistrationCommand(INSTITUTION, SECOND_STUDENT, offering.id()), "registration-capacity-key", "capacity-check", rejectedCorrelation)
        }
        assertEquals("REGISTRATION_CAPACITY_EXCEEDED", capacity.code())
        DriverManager.getConnection(db.jdbcUrl, db.username, db.password).use { connection ->
            connection.prepareStatement("select outcome, correlation_id from academic_audit where operation=? and target_id=? and correlation_id=?").use { query ->
                query.setString(1, "academic.registration.create")
                query.setObject(2, offering.id())
                query.setObject(3, rejectedCorrelation)
                query.executeQuery().use { rows ->
                    assertTrue(rows.next())
                    assertEquals("REJECTED", rows.getString("outcome"))
                    assertEquals(rejectedCorrelation, rows.getObject("correlation_id", UUID::class.java))
                }
            }
        }
        DriverManager.getConnection(db.jdbcUrl, db.username, db.password).use { connection ->
            connection.prepareStatement("update faculty_assignments set active=false where offering_id=?").use { update ->
                update.setObject(1, offering.id())
                update.executeUpdate()
            }
        }
        val inactiveFaculty = assertThrows(AcademicException::class.java) {
            service.createSession(faculty(), SessionCommand(INSTITUTION, offering.id(), LocalDate.of(2026, 9, 1)), "inactive-faculty-key", null, UUID.randomUUID())
        }
        assertEquals("ACADEMIC_SCOPE_DENIED", inactiveFaculty.code())
        DriverManager.getConnection(db.jdbcUrl, db.username, db.password).use { connection ->
            connection.prepareStatement("update faculty_assignments set active=true where offering_id=?").use { update ->
                update.setObject(1, offering.id())
                update.executeUpdate()
            }
        }
        val outsideTerm = assertThrows(AcademicException::class.java) {
            service.createSession(faculty(), SessionCommand(INSTITUTION, offering.id(), LocalDate.of(2028, 1, 1)), "session-outside-term", null, UUID.randomUUID())
        }
        assertEquals("ATTENDANCE_CONTEXT_INVALID", outsideTerm.code())
        val session = service.createSession(faculty(), SessionCommand(INSTITUTION, offering.id(), LocalDate.of(2026, 9, 1)), "session-key-1", null, UUID.randomUUID())
        val zeroReport = service.shortageReport(operator(), INSTITUTION, STUDENT, "report", AttendancePolicy(75, 3650))
        assertEquals(0L, zeroReport.totalSessions())
        assertEquals(0L, zeroReport.attendedSessions())
        assertEquals(0L, zeroReport.absentSessions())
        assertEquals(100, zeroReport.attendancePercent())
        assertEquals(false, zeroReport.shortage())

        val mark = service.mark(faculty(), MarkCommand(INSTITUTION, session.id(), STUDENT, "ABSENT"), "mark-key-1", null, UUID.randomUUID())
        assertEquals(1, mark.version())
        val updatedMark = service.mark(faculty(), MarkCommand(INSTITUTION, session.id(), STUDENT, "PRESENT"), "mark-key-1b", null, UUID.randomUUID())
        assertEquals(2, updatedMark.version())
        val resetMark = service.mark(faculty(), MarkCommand(INSTITUTION, session.id(), STUDENT, "ABSENT"), "mark-key-1c", null, UUID.randomUUID())
        assertEquals(3, resetMark.version())
        assertEquals(1L, service.shortage(operator(), INSTITUTION, STUDENT, "report"))
        val openCorrection = assertThrows(AcademicException::class.java) {
            service.correct(operator(), CorrectionCommand(INSTITUTION, mark.markId(), "PRESENT", "approved"), "correction-open-key", "approved", UUID.randomUUID())
        }
        assertEquals("ATTENDANCE_SESSION_LOCKED", openCorrection.code())
        assertEquals(1L, service.shortage(operator(), INSTITUTION, STUDENT, "report"))
        service.lockSession(operator(), INSTITUTION, session.id(), "lock-key-1", "close", UUID.randomUUID())
        assertThrows(AcademicException::class.java) {
            service.mark(faculty(), MarkCommand(INSTITUTION, session.id(), STUDENT, "PRESENT"), "mark-key-2", null, UUID.randomUUID())
        }
        val corrected = service.correct(operator(), CorrectionCommand(INSTITUTION, mark.markId(), "PRESENT", "approved"), "correction-key-1", "approved", UUID.randomUUID())
        assertEquals(4, corrected.version())
        assertEquals(0L, service.shortage(operator(), INSTITUTION, STUDENT, "report"))

        val secondSession = service.createSession(faculty(), SessionCommand(INSTITUTION, offering.id(), LocalDate.of(2026, 9, 2)), "session-key-2", null, UUID.randomUUID())
        val thirdSession = service.createSession(faculty(), SessionCommand(INSTITUTION, offering.id(), LocalDate.of(2026, 9, 3)), "session-key-3", null, UUID.randomUUID())
        service.mark(faculty(), MarkCommand(INSTITUTION, secondSession.id(), STUDENT, "ABSENT"), "mark-key-3", null, UUID.randomUUID())
        service.mark(faculty(), MarkCommand(INSTITUTION, thirdSession.id(), STUDENT, "EXCUSED"), "mark-key-4", null, UUID.randomUUID())
        val mixedReport = service.shortageReport(operator(), INSTITUTION, STUDENT, "report", AttendancePolicy(75, 3650))
        assertEquals(3L, mixedReport.totalSessions())
        assertEquals(1L, mixedReport.attendedSessions())
        assertEquals(1L, mixedReport.absentSessions())
        assertEquals(33, mixedReport.attendancePercent())
        assertEquals(true, mixedReport.shortage())
        val lenientReport = service.shortageReport(operator(), INSTITUTION, STUDENT, "report", AttendancePolicy(33, 3650))
        assertEquals(false, lenientReport.shortage())
    }

    companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101")
        private val STUDENT = UUID.fromString("00000000-0000-0000-0000-000000000201")
        private val SECOND_STUDENT = UUID.fromString("00000000-0000-0000-0000-000000000202")

        private fun operator(): Authentication = Authentication.build(
            "operator",
            listOf("institution-operator"),
            mapOf("iss" to "issuer", "institution_id" to INSTITUTION.toString(), "authorization_projection_fresh" to "true"),
        )

        private fun faculty(): Authentication = Authentication.build(
            "faculty",
            listOf("faculty"),
            mapOf("iss" to "issuer", "institution_id" to INSTITUTION.toString(), "authorization_projection_fresh" to "true"),
        )
    }
}
