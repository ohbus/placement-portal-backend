package com.subhrodip.placementportal.academics

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.LocalDate
import java.util.UUID
import javax.sql.DataSource

/** Exercises the mutation paths without requiring a second database container. */
class AcademicServiceProxyCoverageTest {
    private val operator = Authentication.build(
        "operator",
        listOf("institution-operator"),
        mapOf("iss" to "issuer", "institution_id" to INSTITUTION.toString(), "authorization_projection_fresh" to "true"),
    )
    private val faculty = Authentication.build(
        "faculty",
        listOf("faculty"),
        mapOf("iss" to "issuer", "institution_id" to INSTITUTION.toString(), "authorization_projection_fresh" to "true"),
    )

    @Test
    fun executesAllMutationFamiliesWithScopedJdbc() {
        val service = AcademicService(dataSource(), ObjectMapper().findAndRegisterModules())
        val year = service.createYear(operator, YearCommand(INSTITUTION, "2026-27", LocalDate.of(2026, 8, 1), LocalDate.of(2027, 7, 31)), "year-key-1", "setup", UUID.randomUUID()).id()
        val term = service.createTerm(operator, TermCommand(INSTITUTION, year, "Autumn", LocalDate.of(2026, 8, 1), LocalDate.of(2026, 12, 31)), "term-key-1", "setup", UUID.randomUUID()).id()
        val programme = service.createProgramme(operator, ProgrammeCommand(INSTITUTION, "BSC", "Computer Science"), "programme-key-1", "setup", UUID.randomUUID()).id()
        service.createCurriculum(operator, CurriculumCommand(INSTITUTION, programme, "v1", true), "curriculum-key-1", "setup", UUID.randomUUID())
        val course = service.createCourse(operator, CourseCommand(INSTITUTION, "CS101", "Foundations", 4.0, emptyList()), "course-key-1", "setup", UUID.randomUUID()).id()
        val offering = service.createOffering(operator, OfferingCommand(INSTITUTION, term, course, "A", 10, "faculty"), "offering-key-1", "setup", UUID.randomUUID()).id()
        service.register(operator, RegistrationCommand(INSTITUTION, STUDENT, offering), "registration-key-1", "setup", UUID.randomUUID())
        val session = service.createSession(faculty, SessionCommand(INSTITUTION, offering, LocalDate.of(2026, 9, 1)), "session-key-1", "faculty attendance", UUID.randomUUID()).id()
        val marked = service.mark(faculty, MarkCommand(INSTITUTION, session, STUDENT, "ABSENT"), "mark-key-1", "faculty attendance", UUID.randomUUID())
        assertEquals(1, marked.version())
        assertEquals(1L, service.shortage(operator, INSTITUTION, STUDENT, "report"))
        val report = service.shortageReport(operator, INSTITUTION, STUDENT, "report", AttendancePolicy(75, 30))
        assertEquals(1L, report.totalSessions())
        assertEquals(0L, report.attendedSessions())
        assertTrue(report.shortage())
        assertEquals("LOCKED", service.lockSession(operator, INSTITUTION, session, "lock-key-1", "close", UUID.randomUUID()).state())
        assertEquals("PRESENT", service.correct(operator, CorrectionCommand(INSTITUTION, marked.markId(), "PRESENT", "approved"), "correction-key-1", "approved", UUID.randomUUID()).status())
    }

    companion object {
        private val INSTITUTION = UUID.randomUUID()
        private val STUDENT = UUID.randomUUID()

        private fun dataSource(): DataSource {
            val sql = arrayOf("")
            val rows = Proxy.newProxyInstance(
                ResultSet::class.java.classLoader,
                arrayOf(ResultSet::class.java),
                InvocationHandler { _, method, args ->
                    when (method.name) {
                        "next" -> !sql[0].contains("where offering_id=? and institution_id=? and student_id=?")
                        "getString" -> when {
                            args != null && args.size == 1 && "prerequisites" == args[0].toString() -> "[]"
                            args != null && args.size == 1 && args[0] is Int -> "faculty"
                            else -> "OPEN"
                        }
                        "getLong" -> if (sql[0].contains("from attendance_marks m")) {
                            if (args != null && args.size == 1 && "attended" == args[0].toString()) 0L else 1L
                        } else {
                            0L
                        }
                        "getInt" -> 1
                        "getObject" -> if (args != null && args.size == 2) UUID.randomUUID() else null
                        "close" -> null
                        else -> defaultValue(method.returnType)
                    }
                },
            ) as ResultSet
            val statement = Proxy.newProxyInstance(
                PreparedStatement::class.java.classLoader,
                arrayOf(PreparedStatement::class.java),
                InvocationHandler { _, method, _ ->
                    when (method.name) {
                        "executeUpdate" -> 1
                        "executeQuery" -> rows
                        "close" -> null
                        else -> defaultValue(method.returnType)
                    }
                },
            ) as PreparedStatement
            val connection = Proxy.newProxyInstance(
                Connection::class.java.classLoader,
                arrayOf(Connection::class.java),
                InvocationHandler { _, method, args ->
                    when (method.name) {
                        "prepareStatement" -> {
                            sql[0] = if (args == null || args.isEmpty()) "" else args[0].toString()
                            statement
                        }
                        "setAutoCommit", "commit", "rollback", "close" -> null
                        else -> defaultValue(method.returnType)
                    }
                },
            ) as Connection
            return Proxy.newProxyInstance(
                DataSource::class.java.classLoader,
                arrayOf(DataSource::class.java),
                InvocationHandler { _, method, _ ->
                    if ("getConnection" == method.name) connection else defaultValue(method.returnType)
                },
            ) as DataSource
        }

        private fun defaultValue(type: Class<*>): Any? {
            if (!type.isPrimitive) return null
            return when (type) {
                Boolean::class.javaPrimitiveType -> false
                Byte::class.javaPrimitiveType -> 0.toByte()
                Short::class.javaPrimitiveType -> 0.toShort()
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                Float::class.javaPrimitiveType -> 0F
                Double::class.javaPrimitiveType -> 0.0
                Char::class.javaPrimitiveType -> '\u0000'
                else -> null
            }
        }
    }
}
