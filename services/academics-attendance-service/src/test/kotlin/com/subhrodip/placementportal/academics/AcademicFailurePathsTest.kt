package com.subhrodip.placementportal.academics

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.time.LocalDate
import java.util.UUID
import javax.sql.DataSource

class AcademicFailurePathsTest {
    @Test
    fun everyMutationReplaysWithoutWritingDomainAuditOrOutbox() {
        for (mutation in MUTATIONS) {
            val jdbc = Jdbc()
            val first = mutation(jdbc.service())
            assertNotNull(first)
            jdbc.replay = true
            jdbc.sql.clear()
            assertEquals(first, mutation(jdbc.service()))
            assertTrue(jdbc.sql.none { it.startsWith("insert into academic_audit") || it.startsWith("insert into academic_outbox") })
        }
    }

    @Test
    fun failedWritesRollBackAndSurfaceDatabaseFailure() {
        val jdbc = Jdbc()
        jdbc.failure = "insert into academic_outbox"
        assertCode("ACADEMIC_DATABASE_UNAVAILABLE") { MUTATIONS[0](jdbc.service()) }
        assertEquals(1, jdbc.rollbacks)
        assertEquals(0, jdbc.commits)
        jdbc.failure = "getConnection"
        assertCode("ACADEMIC_DATABASE_UNAVAILABLE") { jdbc.service().shortage(OPERATOR, ID, ID, "report") }
        assertCode("ACADEMIC_DATABASE_UNAVAILABLE") { MUTATIONS[7](jdbc.service()) }
    }

    @Test
    fun idempotencyFailsClosedForConflictsMissingPendingAndCorruptResults() {
        for (result in listOf("conflict", "missing", "{}", "invalid")) {
            val jdbc = Jdbc()
            MUTATIONS[0](jdbc.service())
            jdbc.replay = true
            when (result) {
                "conflict" -> jdbc.intent = "different"
                "missing" -> jdbc.missing = "select intent_hash"
                else -> jdbc.result = result
            }
            val expected = when (result) {
                "conflict" -> "ACADEMIC_IDEMPOTENCY_CONFLICT"
                "missing" -> "ACADEMIC_DATABASE_UNAVAILABLE"
                "{}" -> "ACADEMIC_IDEMPOTENCY_IN_PROGRESS"
                else -> "ACADEMIC_IDEMPOTENCY_CORRUPT"
            }
            assertCode(expected) { MUTATIONS[0](jdbc.service()) }
        }
        val jdbc = Jdbc()
        MUTATIONS[8](jdbc.service())
        jdbc.replay = true
        jdbc.result = "invalid"
        assertCode("ACADEMIC_IDEMPOTENCY_CORRUPT") { MUTATIONS[8](jdbc.service()) }
    }

    @Test
    fun rejectsUnavailableScopedReferencesBeforeWrites() {
        val missing = arrayOf(
            "select 1 from academic_years",
            "select 1 from programmes",
            "select 1 from terms",
            "select 1 from courses",
            "select o.capacity",
            "select 1 from offerings",
            "select 1 from attendance_sessions",
            "select 1 from registrations r",
            "insert into attendance_marks",
            "select status,session_id",
            "select faculty_subject",
        )
        val operations = intArrayOf(1, 3, 5, 5, 6, 7, 8, 8, 8, 9, 7)
        val codes = arrayOf(
            "ACADEMIC_REFERENCE_INVALID",
            "ACADEMIC_REFERENCE_INVALID",
            "ACADEMIC_REFERENCE_INVALID",
            "ACADEMIC_REFERENCE_INVALID",
            "REGISTRATION_OFFERING_INVALID",
            "ATTENDANCE_CONTEXT_INVALID",
            "ATTENDANCE_SESSION_LOCKED",
            "ATTENDANCE_STUDENT_INVALID",
            "ACADEMIC_DATABASE_UNAVAILABLE",
            "ATTENDANCE_MARK_NOT_FOUND",
            "ACADEMIC_SCOPE_DENIED",
        )
        for (i in missing.indices) {
            val jdbc = Jdbc()
            jdbc.missing = missing[i]
            val mutation = MUTATIONS[operations[i]]
            assertCode(codes[i]) { mutation(jdbc.service()) }
        }
    }

    @Test
    fun rejectsRegistrationCapacityDuplicatesAndMalformedPrerequisites() {
        val closed = Jdbc()
        closed.state = "CLOSED"
        assertCode("REGISTRATION_OFFERING_INVALID") { MUTATIONS[6](closed.service()) }
        val full = Jdbc()
        full.count = 10
        assertCode("REGISTRATION_CAPACITY_EXCEEDED") { MUTATIONS[6](full.service()) }
        val duplicate = Jdbc()
        duplicate.duplicate = true
        assertCode("REGISTRATION_DUPLICATE") { MUTATIONS[6](duplicate.service()) }
        for (prerequisites in listOf("invalid", "[\"invalid\"]", "[\"$ID\"]")) {
            val jdbc = Jdbc()
            jdbc.prerequisites = prerequisites
            jdbc.missing = "select 1 from registrations r join offerings"
            assertCode(if (prerequisites.contains(ID.toString())) "REGISTRATION_PREREQUISITE_MISSING" else "ACADEMIC_REFERENCE_INVALID") {
                MUTATIONS[6](jdbc.service())
            }
        }
        val satisfied = Jdbc()
        satisfied.prerequisites = "[\"$ID\"]"
        assertNotNull(MUTATIONS[6](satisfied.service()))
        val absent = Jdbc()
        absent.prerequisites = null
        assertNotNull(MUTATIONS[6](absent.service()))
    }

    @Test
    fun rejectsOfferingForInactiveCurriculum() {
        val jdbc = Jdbc()
        jdbc.missing = "select 1 from curricula"
        val offering = OfferingCommand(ID, ID, ID, ID, "A", 10, "faculty")
        assertCode("ACADEMIC_REFERENCE_INVALID") { jdbc.service().createOffering(OPERATOR, offering, KEY, "setup", ID) }
    }

    @Test
    fun controllerRoutesRejectMalformedCorrelationIds() {
        val controller = AcademicController(Jdbc().service())
        for (method in AcademicController::class.java.declaredMethods) {
            if (!Modifier.isPublic(method.modifiers)) continue
            if (method.name == "shortage") continue
            val args = arrayOfNulls<Any>(method.parameterCount)
            val types = method.parameterTypes
            for (i in args.indices) {
                when (types[i]) {
                    Authentication::class.java -> args[i] = OPERATOR
                    UUID::class.java -> args[i] = ID
                    String::class.java -> args[i] = "invalid-correlation"
                    YearCommand::class.java -> args[i] = YearCommand(null, null, null, null)
                    TermCommand::class.java -> args[i] = TermCommand(null, null, null, null, null)
                    ProgrammeCommand::class.java -> args[i] = ProgrammeCommand(null, null, null)
                    CurriculumCommand::class.java -> args[i] = CurriculumCommand(null, null, null, false)
                    CourseCommand::class.java -> args[i] = CourseCommand(null, null, null, 0.0, null)
                    OfferingCommand::class.java -> args[i] = OfferingCommand(null, null, null, null, 0, null)
                    RegistrationCommand::class.java -> args[i] = RegistrationCommand(null, null, null)
                    SessionCommand::class.java -> args[i] = SessionCommand(null, null, null)
                    MarkCommand::class.java -> args[i] = MarkCommand(null, null, null, null)
                    CorrectionCommand::class.java -> args[i] = CorrectionCommand(null, null, null, null)
                }
            }
            val response = method.invoke(controller, *args) as HttpResponse<*>
            assertEquals(HttpStatus.BAD_REQUEST, response.status, method.name)
        }
        assertEquals(HttpStatus.OK, controller.shortage(OPERATOR, ID, ID, "report").status)
        assertEquals(HttpStatus.BAD_REQUEST, controller.year(OPERATOR, KEY, "setup", " ", YearCommand(null, null, null, null)).status)
        assertEquals(HttpStatus.CREATED, controller.year(OPERATOR, KEY, "setup", ID.toString(), YearCommand(ID, "year", DATE, DATE.plusYears(1))).status)
    }

    @Test
    fun controllerMapsDatabaseSerializationReasonAndUnexpectedFailures() {
        val unavailableJdbc = Jdbc()
        unavailableJdbc.failure = "getConnection"
        val unavailableController = AcademicController(unavailableJdbc.service())
        val dbUnavailable = unavailableController.year(OPERATOR, KEY, "setup", ID.toString(), YearCommand(ID, "year", DATE, DATE.plusYears(1)))
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, dbUnavailable.status)
        val dbUnavailableShortage = unavailableController.shortage(OPERATOR, ID, ID, "report")
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, dbUnavailableShortage.status)

        val brokenMapper = object : ObjectMapper() {
            override fun writeValueAsBytes(value: Any?): ByteArray {
                throw object : JsonProcessingException("synthetic failure") {}
            }
        }
        val serializationController = AcademicController(AcademicService(Jdbc().source(), brokenMapper))
        val serializationFailed = serializationController.year(OPERATOR, KEY, "setup", ID.toString(), YearCommand(ID, "year", DATE, DATE.plusYears(1)))
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, serializationFailed.status)

        val reasonRequired = AcademicController(Jdbc().service()).year(OPERATOR, KEY, null, ID.toString(), YearCommand(ID, "year", DATE, DATE.plusYears(1)))
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, reasonRequired.status)

        val explodingAuth = Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(Authentication::class.java),
            InvocationHandler { _, method, _ ->
                when (method.name) {
                    "getAttributes" -> throw IllegalStateException("synthetic runtime failure")
                    "getName" -> "operator"
                    else -> emptyList<String>()
                }
            },
        ) as Authentication
        val createUnexpected = AcademicController(Jdbc().service()).year(explodingAuth, KEY, "setup", ID.toString(), YearCommand(ID, "year", DATE, DATE.plusYears(1)))
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, createUnexpected.status)
        val shortageUnexpected = AcademicController(Jdbc().service()).shortage(explodingAuth, ID, ID, "report")
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, shortageUnexpected.status)
        val reportUnexpected = AcademicController(Jdbc().service()).shortageReport(explodingAuth, ID, ID, "report", 75, 30)
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, reportUnexpected.status)
    }

    @Test
    fun nullFacultySubjectFailsClosedAndShortageReportEnforcesPolicyBounds() {
        val jdbc = Jdbc()
        jdbc.facultySubject = null
        assertCode("FACULTY_ASSIGNMENT_DENIED") { MUTATIONS[7](jdbc.service()) }
        assertCode("FACULTY_ASSIGNMENT_DENIED") { MUTATIONS[8](jdbc.service()) }

        assertThrows(IllegalArgumentException::class.java) { AttendancePolicy(-1, 30) }
        assertThrows(IllegalArgumentException::class.java) { AttendancePolicy(101, 30) }
        assertThrows(IllegalArgumentException::class.java) { AttendancePolicy(75, 0) }
        val controller = AcademicController(Jdbc().service())
        assertEquals(HttpStatus.BAD_REQUEST, controller.shortageReport(OPERATOR, ID, ID, "report", null, 30).status)
        assertEquals(HttpStatus.BAD_REQUEST, controller.shortageReport(OPERATOR, ID, ID, "report", 75, 0).status)
        assertEquals(HttpStatus.BAD_REQUEST, controller.shortageReport(OPERATOR, ID, ID, "report", 101, 30).status)
        assertEquals(HttpStatus.OK, controller.shortageReport(OPERATOR, ID, ID, "report", 0, 1).status)
        assertEquals(HttpStatus.OK, controller.shortageReport(OPERATOR, ID, ID, "report", 100, 1).status)
    }

    @Test
    fun validatesEveryRequiredCommandFieldBeforeJdbc() {
        val service = AcademicService(null, ObjectMapper())
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createYear(OPERATOR, null, KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createYear(OPERATOR, YearCommand(null, "year", DATE, DATE.plusYears(1)), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createYear(OPERATOR, YearCommand(ID, null, DATE, DATE.plusYears(1)), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createYear(OPERATOR, YearCommand(ID, "year", null, DATE.plusYears(1)), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createYear(OPERATOR, YearCommand(ID, "year", DATE, null), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createTerm(OPERATOR, null, KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createTerm(OPERATOR, TermCommand(null, ID, "term", DATE, DATE.plusMonths(1)), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createTerm(OPERATOR, TermCommand(ID, null, "term", DATE, DATE.plusMonths(1)), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createTerm(OPERATOR, TermCommand(ID, ID, null, DATE, DATE.plusMonths(1)), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createTerm(OPERATOR, TermCommand(ID, ID, "term", null, DATE.plusMonths(1)), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createTerm(OPERATOR, TermCommand(ID, ID, "term", DATE, null), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createProgramme(OPERATOR, null, KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createProgramme(OPERATOR, ProgrammeCommand(null, "CS", "Course"), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createProgramme(OPERATOR, ProgrammeCommand(ID, null, "Course"), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createProgramme(OPERATOR, ProgrammeCommand(ID, "CS", null), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createCurriculum(OPERATOR, null, KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createCurriculum(OPERATOR, CurriculumCommand(null, ID, "v1", true), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createCurriculum(OPERATOR, CurriculumCommand(ID, null, "v1", true), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createCurriculum(OPERATOR, CurriculumCommand(ID, ID, null, true), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createCourse(OPERATOR, null, KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createCourse(OPERATOR, CourseCommand(null, "CS", "Course", 1.0, emptyList()), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createCourse(OPERATOR, CourseCommand(ID, null, "Course", 1.0, emptyList()), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createCourse(OPERATOR, CourseCommand(ID, "CS", null, 1.0, emptyList()), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createOffering(OPERATOR, null, KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createOffering(OPERATOR, OfferingCommand(null, ID, ID, "A", 1, "faculty"), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createOffering(OPERATOR, OfferingCommand(ID, null, ID, "A", 1, "faculty"), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createOffering(OPERATOR, OfferingCommand(ID, ID, null, "A", 1, "faculty"), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createOffering(OPERATOR, OfferingCommand(ID, ID, ID, null, 1, "faculty"), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.register(OPERATOR, null, KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.register(OPERATOR, RegistrationCommand(null, ID, ID), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.register(OPERATOR, RegistrationCommand(ID, null, ID), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.register(OPERATOR, RegistrationCommand(ID, ID, null), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createSession(OPERATOR, null, KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createSession(OPERATOR, SessionCommand(null, ID, DATE), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createSession(OPERATOR, SessionCommand(ID, null, DATE), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createSession(OPERATOR, SessionCommand(ID, ID, null), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.mark(OPERATOR, null, KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.mark(OPERATOR, MarkCommand(null, ID, ID, "PRESENT"), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.mark(OPERATOR, MarkCommand(ID, null, ID, "PRESENT"), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.mark(OPERATOR, MarkCommand(ID, ID, null, "PRESENT"), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.correct(OPERATOR, null, KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.correct(OPERATOR, CorrectionCommand(null, ID, "PRESENT", "reason"), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.correct(OPERATOR, CorrectionCommand(ID, null, "PRESENT", "reason"), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.correct(OPERATOR, CorrectionCommand(ID, ID, "PRESENT", null), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createCourse(OPERATOR, CourseCommand(ID, "CS", "Course", 0.0, emptyList()), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createCourse(OPERATOR, CourseCommand(ID, "CS", "Course", 101.0, emptyList()), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createOffering(OPERATOR, OfferingCommand(ID, ID, ID, "A", 0, "faculty"), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.createOffering(OPERATOR, OfferingCommand(ID, ID, ID, "A", 10001, "faculty"), KEY, "setup", ID) }
        assertCode("ACADEMIC_INVALID_REQUEST") { service.lockSession(OPERATOR, ID, null, KEY, "setup", ID) }
        for (key in listOf(null, "short", "x".repeat(129))) {
            assertCode("ACADEMIC_IDEMPOTENCY_KEY_INVALID") { service.createProgramme(OPERATOR, ProgrammeCommand(ID, "CS", "Course"), key, "setup", ID) }
        }
    }

    @Test
    fun serializationFailuresRollBackRatherThanPublishing() {
        val jdbc = Jdbc()
        val brokenIntent = object : ObjectMapper() {
            override fun writeValueAsBytes(value: Any?): ByteArray {
                throw object : JsonProcessingException("synthetic failure") {}
            }
        }
        assertCode("ACADEMIC_SERIALIZATION_FAILED") { MUTATIONS[0](AcademicService(jdbc.source(), brokenIntent)) }
        val brokenResult = object : ObjectMapper() {
            override fun writeValueAsString(value: Any?): String {
                throw object : JsonProcessingException("synthetic failure") {}
            }
        }
        brokenResult.findAndRegisterModules()
        assertCode("ACADEMIC_SERIALIZATION_FAILED") { MUTATIONS[0](AcademicService(jdbc.source(), brokenResult)) }
        assertEquals(2, jdbc.rollbacks)
        assertEquals(0, jdbc.commits)
    }

    private class Jdbc {
        var failure = ""
        var missing = ""
        var state = "OPEN"
        var facultySubject: String? = "faculty"
        var prerequisites: String? = "[]"
        var intent: String? = null
        var result: String? = null
        var replay = false
        var duplicate = false
        var count = 0L
        var commits = 0
        var rollbacks = 0
        val sql = mutableListOf<String>()

        fun service(): AcademicService = AcademicService(source(), ObjectMapper().findAndRegisterModules())

        fun source(): DataSource = proxy(DataSource::class.java) { method, _ ->
            if ("getConnection" == method) {
                if (failure == method) throw SQLException("synthetic failure")
                proxy(Connection::class.java) { name, values ->
                    when (name) {
                        "prepareStatement" -> statement(values!![0] as String)
                        "commit" -> {
                            commits++
                            null
                        }
                        "rollback" -> {
                            rollbacks++
                            null
                        }
                        else -> null
                    }
                }
            } else {
                null
            }
        }

        private fun statement(query: String): PreparedStatement {
            sql.add(query)
            val parameters = hashMapOf<Int, Any?>()
            return proxy(PreparedStatement::class.java) { name, args ->
                when {
                    name.startsWith("set") -> {
                        parameters[args!![0] as Int] = args[1]
                        null
                    }
                    name.startsWith("execute") && failure.isNotEmpty() && query.startsWith(failure) ->
                        throw SQLException("synthetic failure")
                    name == "executeUpdate" -> {
                        if (query.startsWith("insert into academic_idempotency")) {
                            if (!replay) intent = parameters[4] as String?
                            if (replay) 0 else 1
                        } else {
                            if (query.startsWith("update academic_idempotency")) result = parameters[1] as String?
                            1
                        }
                    }
                    name == "executeQuery" -> proxy(ResultSet::class.java) { getter, values ->
                        when (getter) {
                            "next" -> (missing.isEmpty() || !query.startsWith(missing)) &&
                                (!query.startsWith("select 1 from registrations where offering_id") || duplicate)
                            "getString" -> when {
                                query.startsWith("select intent_hash") -> if (values!![0] == 1) intent else result
                                values!![0] == "prerequisites" -> prerequisites
                                values[0] is Int -> facultySubject
                                else -> state
                            }
                            "getLong" -> count
                            "getInt" -> if (values!![0] == "capacity") 10 else 1
                            "getObject" -> ID
                            else -> null
                        }
                    }
                    else -> null
                }
            }
        }
    }

    companion object {
        private val ID = UUID.randomUUID()
        private val OPERATOR = Authentication.build(
            "faculty",
            listOf("institution-operator", "faculty"),
            mapOf("iss" to "issuer", "institution_id" to ID.toString(), "authorization_projection_fresh" to "true"),
        )
        private val DATE = LocalDate.of(2026, 9, 1)
        private const val KEY = "synthetic-key"
        private val MUTATIONS: List<(AcademicService) -> Any> = listOf(
            { s -> s.createYear(OPERATOR, YearCommand(ID, "year", DATE, DATE.plusYears(1)), KEY, "setup", ID) },
            { s -> s.createTerm(OPERATOR, TermCommand(ID, ID, "term", DATE, DATE.plusMonths(1)), KEY, "setup", ID) },
            { s -> s.createProgramme(OPERATOR, ProgrammeCommand(ID, "BSC", "Programme"), KEY, "setup", ID) },
            { s -> s.createCurriculum(OPERATOR, CurriculumCommand(ID, ID, "v1", false), KEY, "setup", ID) },
            { s -> s.createCourse(OPERATOR, CourseCommand(ID, "CS", "Course", 1.0, null), KEY, "setup", null) },
            { s -> s.createOffering(OPERATOR, OfferingCommand(ID, ID, ID, "A", 10, "faculty"), KEY, "setup", ID) },
            { s -> s.register(OPERATOR, RegistrationCommand(ID, ID, ID), KEY, "setup", ID) },
            { s -> s.createSession(OPERATOR, SessionCommand(ID, ID, DATE), KEY, "setup", ID) },
            { s -> s.mark(OPERATOR, MarkCommand(ID, ID, ID, "PRESENT"), KEY, "setup", ID) },
            { s -> s.correct(OPERATOR, CorrectionCommand(ID, ID, "PRESENT", "approved"), KEY, null, ID) },
            { s -> s.lockSession(OPERATOR, ID, ID, KEY, "setup", ID) },
        )

        private fun assertCode(code: String, operation: () -> Unit) {
            assertEquals(code, assertThrows(AcademicException::class.java) { operation() }.code())
        }

        private fun <T> proxy(type: Class<T>, call: (String, Array<Any?>?) -> Any?): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), InvocationHandler { _, method, args -> call(method.name, args) }))
    }
}
