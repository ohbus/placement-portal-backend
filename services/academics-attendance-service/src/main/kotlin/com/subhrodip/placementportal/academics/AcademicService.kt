package com.subhrodip.placementportal.academics

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import io.micrometer.core.instrument.Metrics
import io.micronaut.data.connection.annotation.Connectable
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import java.security.MessageDigest
import java.sql.Connection
import java.sql.Date
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.util.HexFormat
import java.util.Locale
import java.util.UUID
import javax.sql.DataSource
import kotlin.math.roundToInt

@Singleton
@Connectable
open class AcademicService(
    private val dataSource: DataSource?,
    private val objectMapper: ObjectMapper,
) {
    fun createYear(
        authentication: Authentication?,
        command: YearCommand?,
        key: String?,
        reason: String?,
        correlationId: UUID?,
    ): AcademicResult {
        if (command == null || command.institutionId == null || command.name.isNullOrBlank() ||
            command.startsOn == null || command.endsOn == null || !command.startsOn.isBefore(command.endsOn)
        ) {
            throw invalid()
        }
        val institutionId = command.institutionId
        val name = command.name.trim()
        val startsOn = command.startsOn
        val endsOn = command.endsOn
        AcademicAuthorization.requireInstitution(authentication, institutionId, reason)
        requireKey(key)
        val idempotencyKey = key!!
        val id = UUID.randomUUID()
        return tx { connection ->
            val intent = hash(command)
            val prior = claim(connection, "academic.year.create", institutionId, idempotencyKey, intent)
            if (prior != null) {
                return@tx readResult(prior)
            }
            connection.prepareStatement("insert into academic_years(year_id,institution_id,name,starts_on,ends_on,state) values(?,?,?,?,?,'ACTIVE')").use { statement ->
                statement.setObject(1, id)
                statement.setObject(2, institutionId)
                statement.setString(3, name)
                statement.setDate(4, Date.valueOf(startsOn))
                statement.setDate(5, Date.valueOf(endsOn))
                statement.executeUpdate()
            }
            audit(connection, authentication!!, institutionId, "academic.year.create", id, reason, correlationId)
            outbox(connection, institutionId, "academic.year.created", id)
            val result = AcademicResult(id, institutionId, "ACTIVE", Instant.now())
            complete(connection, "academic.year.create", institutionId, idempotencyKey, intent, json(result))
            result
        }
    }

    fun createCourse(
        authentication: Authentication?,
        command: CourseCommand?,
        key: String?,
        reason: String?,
        correlationId: UUID?,
    ): AcademicResult {
        if (command == null || command.institutionId == null || command.code.isNullOrBlank() ||
            command.name.isNullOrBlank() || command.credits <= 0 || command.credits > 100
        ) {
            throw invalid()
        }
        val institutionId = command.institutionId
        val code = command.code.trim()
        val name = command.name.trim()
        AcademicAuthorization.requireInstitution(authentication, institutionId, reason)
        requireKey(key)
        val idempotencyKey = key!!
        val id = UUID.randomUUID()
        return tx { connection ->
            val intent = hash(command)
            val prior = claim(connection, "academic.course.create", institutionId, idempotencyKey, intent)
            if (prior != null) return@tx readResult(prior)
            connection.prepareStatement("insert into courses(course_id,institution_id,code,name,credits,prerequisites,state) values(?,?,?,?,?,cast(? as jsonb),'ACTIVE')").use { statement ->
                statement.setObject(1, id)
                statement.setObject(2, institutionId)
                statement.setString(3, code)
                statement.setString(4, name)
                statement.setDouble(5, command.credits)
                statement.setString(6, json(command.prerequisites ?: emptyList<UUID>()))
                statement.executeUpdate()
            }
            audit(connection, authentication!!, institutionId, "academic.course.create", id, reason, correlationId)
            outbox(connection, institutionId, "academic.course.created", id)
            val result = AcademicResult(id, institutionId, "ACTIVE", Instant.now())
            complete(connection, "academic.course.create", institutionId, idempotencyKey, intent, json(result))
            result
        }
    }

    fun createTerm(
        authentication: Authentication?,
        command: TermCommand?,
        key: String?,
        reason: String?,
        correlationId: UUID?,
    ): AcademicResult {
        if (command == null || command.institutionId == null || command.yearId == null ||
            command.name.isNullOrBlank() || command.startsOn == null || command.endsOn == null ||
            !command.startsOn.isBefore(command.endsOn)
        ) {
            throw invalid()
        }
        val institutionId = command.institutionId
        val yearId = command.yearId
        val name = command.name.trim()
        val startsOn = command.startsOn
        val endsOn = command.endsOn
        AcademicAuthorization.requireInstitution(authentication, institutionId, reason)
        requireKey(key)
        val idempotencyKey = key!!
        val id = UUID.randomUUID()
        return tx { connection ->
            val intent = hash(command)
            val prior = claim(connection, "academic.term.create", institutionId, idempotencyKey, intent)
            if (prior != null) return@tx readResult(prior)
            if (!exists(
                    connection,
                    "select 1 from academic_years where year_id=? and institution_id=? and state='ACTIVE' and starts_on <= ? and ends_on >= ?",
                    yearId,
                    institutionId,
                    Date.valueOf(startsOn),
                    Date.valueOf(endsOn),
                )
            ) {
                throw AcademicException("ACADEMIC_REFERENCE_INVALID", "academic year is unavailable")
            }
            connection.prepareStatement("insert into terms(term_id,institution_id,year_id,name,starts_on,ends_on,state) values(?,?,?,?,?,?,'ACTIVE')").use { statement ->
                statement.setObject(1, id)
                statement.setObject(2, institutionId)
                statement.setObject(3, yearId)
                statement.setString(4, name)
                statement.setDate(5, Date.valueOf(startsOn))
                statement.setDate(6, Date.valueOf(endsOn))
                statement.executeUpdate()
            }
            audit(connection, authentication!!, institutionId, "academic.term.create", id, reason, correlationId)
            outbox(connection, institutionId, "academic.term.created", id)
            val result = AcademicResult(id, institutionId, "ACTIVE", Instant.now())
            complete(connection, "academic.term.create", institutionId, idempotencyKey, intent, json(result))
            result
        }
    }

    fun createProgramme(
        authentication: Authentication?,
        command: ProgrammeCommand?,
        key: String?,
        reason: String?,
        correlationId: UUID?,
    ): AcademicResult {
        if (command == null || command.institutionId == null || command.code.isNullOrBlank() || command.name.isNullOrBlank()) {
            throw invalid()
        }
        val institutionId = command.institutionId
        val code = command.code.trim()
        val name = command.name.trim()
        AcademicAuthorization.requireInstitution(authentication, institutionId, reason)
        requireKey(key)
        val idempotencyKey = key!!
        val id = UUID.randomUUID()
        return tx { connection ->
            val intent = hash(command)
            val prior = claim(connection, "academic.programme.create", institutionId, idempotencyKey, intent)
            if (prior != null) return@tx readResult(prior)
            connection.prepareStatement("insert into programmes(programme_id,institution_id,code,name,state) values(?,?,?,?, 'ACTIVE')").use { statement ->
                statement.setObject(1, id)
                statement.setObject(2, institutionId)
                statement.setString(3, code)
                statement.setString(4, name)
                statement.executeUpdate()
            }
            audit(connection, authentication!!, institutionId, "academic.programme.create", id, reason, correlationId)
            outbox(connection, institutionId, "academic.programme.created", id)
            val result = AcademicResult(id, institutionId, "ACTIVE", Instant.now())
            complete(connection, "academic.programme.create", institutionId, idempotencyKey, intent, json(result))
            result
        }
    }

    fun createCurriculum(
        authentication: Authentication?,
        command: CurriculumCommand?,
        key: String?,
        reason: String?,
        correlationId: UUID?,
    ): AcademicResult {
        if (command == null || command.institutionId == null || command.programmeId == null || command.version.isNullOrBlank()) {
            throw invalid()
        }
        val institutionId = command.institutionId
        val programmeId = command.programmeId
        val version = command.version.trim()
        AcademicAuthorization.requireInstitution(authentication, institutionId, reason)
        requireKey(key)
        val idempotencyKey = key!!
        val id = UUID.randomUUID()
        return tx { connection ->
            val intent = hash(command)
            val prior = claim(connection, "academic.curriculum.create", institutionId, idempotencyKey, intent)
            if (prior != null) return@tx readResult(prior)
            if (!exists(connection, "select 1 from programmes where programme_id=? and institution_id=? and state='ACTIVE'", programmeId, institutionId)) {
                throw AcademicException("ACADEMIC_REFERENCE_INVALID", "programme is unavailable")
            }
            connection.prepareStatement("insert into curricula(curriculum_id,institution_id,programme_id,version,active) values(?,?,?,?,?)").use { statement ->
                statement.setObject(1, id)
                statement.setObject(2, institutionId)
                statement.setObject(3, programmeId)
                statement.setString(4, version)
                statement.setBoolean(5, command.active)
                statement.executeUpdate()
            }
            audit(connection, authentication!!, institutionId, "academic.curriculum.create", id, reason, correlationId)
            outbox(connection, institutionId, "academic.curriculum.created", id)
            val result = AcademicResult(id, institutionId, if (command.active) "ACTIVE" else "INACTIVE", Instant.now())
            complete(connection, "academic.curriculum.create", institutionId, idempotencyKey, intent, json(result))
            result
        }
    }

    fun createOffering(
        authentication: Authentication?,
        command: OfferingCommand?,
        key: String?,
        reason: String?,
        correlationId: UUID?,
    ): AcademicResult {
        if (command == null || command.institutionId == null || command.termId == null ||
            command.courseId == null || command.section.isNullOrBlank() || command.capacity <= 0 || command.capacity > 10000
        ) {
            throw invalid()
        }
        val institutionId = command.institutionId
        val termId = command.termId
        val courseId = command.courseId
        val section = command.section.trim()
        AcademicAuthorization.requireInstitution(authentication, institutionId, reason)
        requireKey(key)
        val idempotencyKey = key!!
        val id = UUID.randomUUID()
        return tx { connection ->
            val intent = hash(command)
            val prior = claim(connection, "academic.offering.create", institutionId, idempotencyKey, intent)
            if (prior != null) return@tx readResult(prior)
            if (!exists(connection, "select 1 from terms where term_id=? and institution_id=? and state='ACTIVE'", termId, institutionId) ||
                !exists(connection, "select 1 from courses where course_id=? and institution_id=? and state='ACTIVE'", courseId, institutionId)
            ) {
                throw AcademicException("ACADEMIC_REFERENCE_INVALID", "term or course is outside institution scope")
            }
            if (command.curriculumId != null && !exists(
                    connection,
                    "select 1 from curricula where curriculum_id=? and institution_id=? and active=true",
                    command.curriculumId,
                    institutionId,
                )
            ) {
                throw AcademicException("ACADEMIC_REFERENCE_INVALID", "curriculum is inactive or outside institution scope")
            }
            connection.prepareStatement("insert into offerings(offering_id,institution_id,term_id,course_id,curriculum_id,section,capacity,faculty_subject,state) values(?,?,?,?,?,?,?,?,'OPEN')").use { statement ->
                statement.setObject(1, id)
                statement.setObject(2, institutionId)
                statement.setObject(3, termId)
                statement.setObject(4, courseId)
                statement.setObject(5, command.curriculumId)
                statement.setString(6, section)
                statement.setInt(7, command.capacity)
                statement.setString(8, command.facultySubject?.trim())
                statement.executeUpdate()
            }
            audit(connection, authentication!!, institutionId, "academic.offering.create", id, reason, correlationId)
            if (!command.facultySubject.isNullOrBlank()) {
                connection.prepareStatement("insert into faculty_assignments(assignment_id,institution_id,offering_id,faculty_subject) values(?,?,?,?)").use { assignment ->
                    assignment.setObject(1, UUID.randomUUID())
                    assignment.setObject(2, institutionId)
                    assignment.setObject(3, id)
                    assignment.setString(4, command.facultySubject.trim())
                    assignment.executeUpdate()
                }
            }
            outbox(connection, institutionId, "academic.offering.created", id)
            val result = AcademicResult(id, institutionId, "OPEN", Instant.now())
            complete(connection, "academic.offering.create", institutionId, idempotencyKey, intent, json(result))
            result
        }
    }

    fun register(
        authentication: Authentication?,
        command: RegistrationCommand?,
        key: String?,
        reason: String?,
        correlationId: UUID?,
    ): AcademicResult {
        if (command == null || command.institutionId == null || command.studentId == null || command.offeringId == null) {
            throw invalid()
        }
        val institutionId = command.institutionId
        val studentId = command.studentId
        val offeringId = command.offeringId
        AcademicAuthorization.requireRegistration(authentication, institutionId, studentId, reason)
        requireKey(key)
        val idempotencyKey = key!!
        val id = UUID.randomUUID()
        return try {
            tx { connection ->
                val intent = hash(command)
                val prior = claim(connection, "academic.registration.create", institutionId, idempotencyKey, intent)
                if (prior != null) return@tx readResult(prior)
                connection.prepareStatement(
                    "select o.capacity,o.state,c.prerequisites from offerings o join courses c on c.course_id=o.course_id " +
                        "join terms t on t.term_id=o.term_id and t.institution_id=o.institution_id " +
                        "where o.offering_id=? and o.institution_id=? and t.state='ACTIVE' for update",
                ).use { lock ->
                    lock.setObject(1, offeringId)
                    lock.setObject(2, institutionId)
                    lock.executeQuery().use { rs ->
                        if (!rs.next() || "OPEN" != rs.getString("state")) {
                            throw AcademicException("REGISTRATION_OFFERING_INVALID", "offering is not open")
                        }
                        val capacity = rs.getInt("capacity")
                        if (count(connection, "select count(*) from registrations where offering_id=? and institution_id=? and state='ACTIVE'", offeringId, institutionId) >= capacity) {
                            Metrics.counter("placementportal_academics_registration_total", "outcome", "rejected_capacity").increment()
                            throw AcademicException("REGISTRATION_CAPACITY_EXCEEDED", "offering capacity is exhausted")
                        }
                        verifyPrerequisites(connection, institutionId, studentId, rs.getString("prerequisites"))
                    }
                }
                if (exists(connection, "select 1 from registrations where offering_id=? and institution_id=? and student_id=?", offeringId, institutionId, studentId)) {
                    throw AcademicException("REGISTRATION_DUPLICATE", "student is already registered")
                }
                connection.prepareStatement("insert into registrations(registration_id,institution_id,student_id,offering_id,state,created_at) values(?,?,?,?,'ACTIVE',?)").use { statement ->
                    statement.setObject(1, id)
                    statement.setObject(2, institutionId)
                    statement.setObject(3, studentId)
                    statement.setObject(4, offeringId)
                    statement.setTimestamp(5, Timestamp.from(Instant.now()))
                    statement.executeUpdate()
                }
                audit(connection, authentication!!, institutionId, "academic.registration.create", id, reason, correlationId)
                outbox(connection, institutionId, "academic.registration.created", id)
                Metrics.counter("placementportal_academics_registration_total", "outcome", "created").increment()
                val result = AcademicResult(id, institutionId, "ACTIVE", Instant.now())
                complete(connection, "academic.registration.create", institutionId, idempotencyKey, intent, json(result))
                result
            }
        } catch (e: AcademicException) {
            if (e.code() == "REGISTRATION_CAPACITY_EXCEEDED") {
                auditRejection(authentication!!, institutionId, "academic.registration.create", offeringId, reason, correlationId)
            }
            throw e
        }
    }

    fun createSession(
        authentication: Authentication?,
        command: SessionCommand?,
        key: String?,
        reason: String?,
        correlationId: UUID?,
    ): AcademicResult {
        if (command == null || command.institutionId == null || command.offeringId == null || command.sessionDate == null) {
            throw invalid()
        }
        val institutionId = command.institutionId
        val offeringId = command.offeringId
        val sessionDate = command.sessionDate
        AcademicAuthorization.requireFaculty(authentication, institutionId, facultyFor(offeringId, institutionId), reason)
        requireKey(key)
        val idempotencyKey = key!!
        val id = UUID.randomUUID()
        return tx { connection ->
            val intent = hash(command)
            val prior = claim(connection, "attendance.session.create", institutionId, idempotencyKey, intent)
            if (prior != null) return@tx readResult(prior)
            if (!exists(
                    connection,
                    "select 1 from offerings o join terms t on t.term_id=o.term_id and t.institution_id=o.institution_id " +
                        "where o.offering_id=? and o.institution_id=? and o.state='OPEN' and t.state='ACTIVE' and ? between t.starts_on and t.ends_on",
                    offeringId,
                    institutionId,
                    Date.valueOf(sessionDate),
                )
            ) {
                throw AcademicException("ATTENDANCE_CONTEXT_INVALID", "session date is outside the active academic term")
            }
            connection.prepareStatement("insert into attendance_sessions(session_id,institution_id,offering_id,session_date,created_at) values(?,?,?,?,?)").use { statement ->
                statement.setObject(1, id)
                statement.setObject(2, institutionId)
                statement.setObject(3, offeringId)
                statement.setDate(4, Date.valueOf(sessionDate))
                statement.setTimestamp(5, Timestamp.from(Instant.now()))
                statement.executeUpdate()
            }
            audit(connection, authentication!!, institutionId, "attendance.session.create", id, reason, correlationId)
            outbox(connection, institutionId, "attendance.session.created", id)
            val result = AcademicResult(id, institutionId, "OPEN", Instant.now())
            complete(connection, "attendance.session.create", institutionId, idempotencyKey, intent, json(result))
            result
        }
    }

    fun mark(
        authentication: Authentication?,
        command: MarkCommand?,
        key: String?,
        reason: String?,
        correlationId: UUID?,
    ): AttendanceView {
        if (command == null || command.institutionId == null || command.sessionId == null ||
            command.studentId == null || command.status == null || command.status !in ALLOWED_ATTENDANCE_STATUSES
        ) {
            throw invalid()
        }
        val institutionId = command.institutionId
        val sessionId = command.sessionId
        val studentId = command.studentId
        val status = command.status
        requireKey(key)
        val idempotencyKey = key!!
        AcademicAuthorization.requireFaculty(authentication, institutionId, facultyForSession(sessionId, institutionId), reason)
        return tx { connection ->
            val intent = hash(command)
            val prior = claim(connection, "attendance.mark", institutionId, idempotencyKey, intent)
            if (prior != null) return@tx readMark(prior)
            var markId = UUID.randomUUID()
            if (!exists(connection, "select 1 from attendance_sessions where session_id=? and institution_id=? and locked_at is null", sessionId, institutionId)) {
                throw AcademicException("ATTENDANCE_SESSION_LOCKED", "session is locked or unavailable")
            }
            if (!exists(connection, "select 1 from registrations r join attendance_sessions s on s.offering_id=r.offering_id where r.student_id=? and r.institution_id=? and s.session_id=? and r.state='ACTIVE'", studentId, institutionId, sessionId)) {
                throw AcademicException("ATTENDANCE_STUDENT_INVALID", "student is not registered")
            }
            var version = 1
            connection.prepareStatement("insert into attendance_marks(mark_id,institution_id,session_id,student_id,status,updated_at) values(?,?,?,?,?,?) on conflict (institution_id,session_id,student_id) do update set status=excluded.status,version=attendance_marks.version+1,updated_at=excluded.updated_at returning mark_id,version").use { statement ->
                statement.setObject(1, markId)
                statement.setObject(2, institutionId)
                statement.setObject(3, sessionId)
                statement.setObject(4, studentId)
                statement.setString(5, status)
                statement.setTimestamp(6, Timestamp.from(Instant.now()))
                statement.executeQuery().use { rs ->
                    if (!rs.next()) throw AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "attendance mark was not stored")
                    markId = rs.getObject("mark_id", UUID::class.java)
                    version = rs.getInt("version")
                }
            }
            audit(connection, authentication!!, institutionId, "attendance.mark", markId, reason, correlationId)
            outbox(connection, institutionId, "attendance.marked", markId)
            Metrics.counter("placementportal_academics_attendance_total", "outcome", status.lowercase(Locale.ROOT)).increment()
            val result = AttendanceView(markId, institutionId, sessionId, studentId, status, version)
            complete(connection, "attendance.mark", institutionId, idempotencyKey, intent, json(result))
            result
        }
    }

    fun correct(
        authentication: Authentication?,
        command: CorrectionCommand?,
        key: String?,
        reason: String?,
        correlationId: UUID?,
    ): AttendanceView {
        if (command == null || command.institutionId == null || command.markId == null ||
            command.reason.isNullOrBlank() || command.status == null || command.status !in ALLOWED_ATTENDANCE_STATUSES
        ) {
            throw invalid()
        }
        val institutionId = command.institutionId
        val markId = command.markId
        val status = command.status
        val correctionReason = command.reason
        AcademicAuthorization.requireCorrectionAuthority(authentication, institutionId, reason ?: correctionReason)
        requireKey(key)
        val idempotencyKey = key!!
        return tx { connection ->
            val intent = hash(command)
            val prior = claim(connection, "attendance.correct", institutionId, idempotencyKey, intent)
            if (prior != null) return@tx readMark(prior)
            val actor = authentication!!.name
            val oldStatus: String
            val version: Int
            val sessionId: UUID
            val studentId: UUID
            connection.prepareStatement("select status,session_id,student_id,version from attendance_marks where mark_id=? and institution_id=? for update").use { query ->
                query.setObject(1, markId)
                query.setObject(2, institutionId)
                query.executeQuery().use { rs ->
                    if (!rs.next()) throw AcademicException("ATTENDANCE_MARK_NOT_FOUND", "attendance mark is unavailable")
                    oldStatus = rs.getString("status")
                    sessionId = rs.getObject("session_id", UUID::class.java)
                    studentId = rs.getObject("student_id", UUID::class.java)
                    version = rs.getInt("version") + 1
                }
            }
            connection.prepareStatement("select 1 from attendance_sessions where session_id=? and institution_id=? and locked_at is not null for update").use { lock ->
                lock.setObject(1, sessionId)
                lock.setObject(2, institutionId)
                lock.executeQuery().use { rs ->
                    if (!rs.next()) throw AcademicException("ATTENDANCE_SESSION_LOCKED", "attendance session must be locked before correction")
                }
            }
            connection.prepareStatement("update attendance_marks set status=?,version=version+1,updated_at=? where mark_id=? and institution_id=?").use { update ->
                update.setString(1, status)
                update.setTimestamp(2, Timestamp.from(Instant.now()))
                update.setObject(3, markId)
                update.setObject(4, institutionId)
                update.executeUpdate()
            }
            connection.prepareStatement("insert into attendance_corrections(correction_id,institution_id,mark_id,previous_status,corrected_status,reason,actor_subject,created_at) values(?,?,?,?,?,?,?,?)").use { insert ->
                insert.setObject(1, UUID.randomUUID())
                insert.setObject(2, institutionId)
                insert.setObject(3, markId)
                insert.setString(4, oldStatus)
                insert.setString(5, status)
                insert.setString(6, correctionReason)
                insert.setString(7, actor)
                insert.setTimestamp(8, Timestamp.from(Instant.now()))
                insert.executeUpdate()
            }
            audit(connection, authentication, institutionId, "attendance.correct", markId, correctionReason, correlationId)
            outbox(connection, institutionId, "attendance.corrected", markId)
            Metrics.counter("placementportal_academics_attendance_correction_total").increment()
            val result = AttendanceView(markId, institutionId, sessionId, studentId, status, version)
            complete(connection, "attendance.correct", institutionId, idempotencyKey, intent, json(result))
            result
        }
    }

    fun lockSession(
        authentication: Authentication?,
        institutionId: UUID?,
        sessionId: UUID?,
        key: String?,
        reason: String?,
        correlationId: UUID?,
    ): AcademicResult {
        if (institutionId == null || sessionId == null) throw invalid()
        AcademicAuthorization.requireInstitution(authentication, institutionId, reason)
        requireKey(key)
        val idempotencyKey = key!!
        return tx { connection ->
            val intent = hash(listOf(institutionId, sessionId))
            val prior = claim(connection, "attendance.session.lock", institutionId, idempotencyKey, intent)
            if (prior != null) return@tx readResult(prior)
            connection.prepareStatement("update attendance_sessions set locked_at=? where session_id=? and institution_id=? and locked_at is null").use { statement ->
                statement.setTimestamp(1, Timestamp.from(Instant.now()))
                statement.setObject(2, sessionId)
                statement.setObject(3, institutionId)
                if (statement.executeUpdate() != 1) throw AcademicException("ATTENDANCE_SESSION_LOCKED", "session is unavailable or already locked")
            }
            audit(connection, authentication!!, institutionId, "attendance.session.lock", sessionId, reason, correlationId)
            outbox(connection, institutionId, "attendance.session.locked", sessionId)
            val result = AcademicResult(sessionId, institutionId, "LOCKED", Instant.now())
            complete(connection, "attendance.session.lock", institutionId, idempotencyKey, intent, json(result))
            result
        }
    }

    fun shortage(authentication: Authentication?, institutionId: UUID?, studentId: UUID?, reason: String?): Long {
        AcademicAuthorization.requireInstitution(authentication, institutionId, reason)
        if (studentId == null) throw invalid()
        try {
            requireDataSource().connection.use { connection ->
                connection.prepareStatement("select count(*) from attendance_marks m where m.institution_id=? and m.student_id=? and m.status='ABSENT'").use { statement ->
                    statement.setObject(1, institutionId)
                    statement.setObject(2, studentId)
                    statement.executeQuery().use { rs ->
                        rs.next()
                        return rs.getLong(1)
                    }
                }
            }
        } catch (_: SQLException) {
            throw AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "database is unavailable")
        }
    }

    fun shortageReport(
        authentication: Authentication?,
        institutionId: UUID?,
        studentId: UUID?,
        reason: String?,
        policy: AttendancePolicy?,
    ): AttendanceReport {
        AcademicAuthorization.requireInstitution(authentication, institutionId, reason)
        if (studentId == null || policy == null) throw invalid()
        try {
            requireDataSource().connection.use { connection ->
                connection.prepareStatement(
                    "select count(*) as total, count(*) filter (where m.status='PRESENT') as attended, " +
                        "count(*) filter (where m.status='ABSENT') as absent " +
                        "from attendance_marks m join attendance_sessions s on s.session_id=m.session_id " +
                        "where m.institution_id=? and m.student_id=? and s.session_date >= current_date - (? * interval '1 day')",
                ).use { statement ->
                    statement.setObject(1, institutionId)
                    statement.setObject(2, studentId)
                    statement.setInt(3, policy.windowDays)
                    statement.executeQuery().use { rs ->
                        rs.next()
                        val total = rs.getLong("total")
                        val attended = rs.getLong("attended")
                        val absent = rs.getLong("absent")
                        val percent = if (total == 0L) 100 else (attended * 100.0 / total).roundToInt()
                        return AttendanceReport(total, attended, absent, percent, percent < policy.minimumAttendancePercent)
                    }
                }
            }
        } catch (_: SQLException) {
            throw AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "database is unavailable")
        }
    }

    private fun facultyFor(offeringId: UUID, institutionId: UUID): String? = lookup(
        "select faculty_subject from offerings where offering_id=? and institution_id=? " +
            "and exists (select 1 from faculty_assignments where offering_id=offerings.offering_id " +
            "and institution_id=offerings.institution_id and active=true)",
        offeringId,
        institutionId,
    )

    private fun facultyForSession(sessionId: UUID, institutionId: UUID): String? = lookup(
        "select o.faculty_subject from attendance_sessions s join offerings o on o.offering_id=s.offering_id " +
            "where s.session_id=? and s.institution_id=? and exists (select 1 from faculty_assignments a " +
            "where a.offering_id=o.offering_id and a.institution_id=o.institution_id and a.active=true)",
        sessionId,
        institutionId,
    )

    private fun lookup(sql: String, id: UUID, institutionId: UUID): String? {
        try {
            requireDataSource().connection.use { connection ->
                connection.prepareStatement(sql).use { statement ->
                    statement.setObject(1, id)
                    statement.setObject(2, institutionId)
                    statement.executeQuery().use { rs ->
                        if (!rs.next()) throw AcademicException("ACADEMIC_SCOPE_DENIED", "academic reference is unavailable")
                        return rs.getString(1)
                    }
                }
            }
        } catch (_: SQLException) {
            throw AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "database is unavailable")
        }
    }

    private fun exists(connection: Connection, sql: String, vararg args: Any): Boolean {
        connection.prepareStatement(sql).use { statement ->
            args.forEachIndexed { index, arg -> statement.setObject(index + 1, arg) }
            statement.executeQuery().use { rs -> return rs.next() }
        }
    }

    private fun count(connection: Connection, sql: String, vararg args: Any): Long {
        connection.prepareStatement(sql).use { statement ->
            args.forEachIndexed { index, arg -> statement.setObject(index + 1, arg) }
            statement.executeQuery().use { rs ->
                rs.next()
                return rs.getLong(1)
            }
        }
    }

    private fun verifyPrerequisites(connection: Connection, institutionId: UUID, studentId: UUID, prerequisites: String?) {
        try {
            val values = objectMapper.readTree(prerequisites ?: "[]")
            for (value in values) {
                val prerequisite = UUID.fromString(value.asText())
                if (!exists(
                        connection,
                        "select 1 from registrations r join offerings o on o.offering_id=r.offering_id where r.institution_id=? and r.student_id=? and o.course_id=? and r.state='ACTIVE'",
                        institutionId,
                        studentId,
                        prerequisite,
                    )
                ) {
                    throw AcademicException("REGISTRATION_PREREQUISITE_MISSING", "a course prerequisite is not satisfied")
                }
            }
        } catch (exception: IllegalArgumentException) {
            throw AcademicException("ACADEMIC_REFERENCE_INVALID", "course prerequisites are invalid")
        } catch (exception: JsonProcessingException) {
            throw AcademicException("ACADEMIC_REFERENCE_INVALID", "course prerequisites are invalid")
        }
    }

    private fun audit(
        connection: Connection,
        authentication: Authentication,
        institutionId: UUID,
        operation: String,
        target: UUID,
        reason: String?,
        correlation: UUID?,
    ) {
        auditOutcome(connection, authentication, institutionId, operation, target, "SUCCESS", reason, correlation)
    }

    private fun auditRejection(
        authentication: Authentication,
        institutionId: UUID,
        operation: String,
        target: UUID,
        reason: String?,
        correlation: UUID?,
    ) {
        try {
            requireDataSource().connection.use { connection ->
                connection.autoCommit = false
                auditOutcome(connection, authentication, institutionId, operation, target, "REJECTED", reason, correlation)
                connection.commit()
            }
        } catch (_: SQLException) {
            throw AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "database is unavailable")
        }
    }

    private fun auditOutcome(
        connection: Connection,
        authentication: Authentication,
        institutionId: UUID,
        operation: String,
        target: UUID,
        outcome: String,
        reason: String?,
        correlation: UUID?,
    ) {
        connection.prepareStatement("insert into academic_audit(audit_id,institution_id,operation,target_id,outcome,actor_subject,reason,correlation_id,created_at) values(?,?,?,?,?,?,?,?,?)").use { statement ->
            statement.setObject(1, UUID.randomUUID())
            statement.setObject(2, institutionId)
            statement.setString(3, operation)
            statement.setObject(4, target)
            statement.setString(5, outcome)
            statement.setString(6, authentication.name)
            statement.setString(7, reason)
            statement.setObject(8, correlation ?: UUID.randomUUID())
            statement.setTimestamp(9, Timestamp.from(Instant.now()))
            statement.executeUpdate()
        }
    }

    private fun outbox(connection: Connection, institutionId: UUID, eventType: String, aggregateId: UUID) {
        connection.prepareStatement("insert into academic_outbox(event_id,institution_id,event_type,aggregate_id,payload,created_at) values(?,?,?,?,cast(? as jsonb),?)").use { statement ->
            val eventId = UUID.randomUUID()
            statement.setObject(1, eventId)
            statement.setObject(2, institutionId)
            statement.setString(3, eventType)
            statement.setObject(4, aggregateId)
            statement.setString(5, "{\"event_id\":\"$eventId\",\"type\":\"$eventType\",\"institution_id\":\"$institutionId\",\"aggregate_id\":\"$aggregateId\"}")
            statement.setTimestamp(6, Timestamp.from(Instant.now()))
            statement.executeUpdate()
        }
    }

    private fun claim(connection: Connection, operation: String, institutionId: UUID, key: String, intent: String): String? {
        connection.prepareStatement("insert into academic_idempotency(operation,institution_id,idempotency_key,intent_hash,result_json,created_at) values(?,?,?,?, '{}'::jsonb,?) on conflict do nothing").use { insert ->
            insert.setString(1, operation)
            insert.setObject(2, institutionId)
            insert.setString(3, key)
            insert.setString(4, intent)
            insert.setTimestamp(5, Timestamp.from(Instant.now()))
            if (insert.executeUpdate() == 1) return null
        }
        connection.prepareStatement("select intent_hash,result_json::text from academic_idempotency where operation=? and institution_id=? and idempotency_key=?").use { select ->
            select.setString(1, operation)
            select.setObject(2, institutionId)
            select.setString(3, key)
            select.executeQuery().use { rs ->
                if (!rs.next()) throw AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "idempotency record unavailable")
                if (intent != rs.getString(1)) throw AcademicException("ACADEMIC_IDEMPOTENCY_CONFLICT", "idempotency key was reused with different intent")
                val result = rs.getString(2)
                if ("{}" == result) throw AcademicException("ACADEMIC_IDEMPOTENCY_IN_PROGRESS", "idempotent operation is still in progress")
                return result
            }
        }
    }

    private fun complete(connection: Connection, op: String, institution: UUID, key: String, intent: String, result: String) {
        connection.prepareStatement("update academic_idempotency set result_json=cast(? as jsonb) where operation=? and institution_id=? and idempotency_key=? and intent_hash=?").use { update ->
            update.setString(1, result)
            update.setString(2, op)
            update.setObject(3, institution)
            update.setString(4, key)
            update.setString(5, intent)
            update.executeUpdate()
        }
    }

    private fun <T> tx(work: (Connection) -> T): T {
        try {
            requireDataSource().connection.use { connection ->
                connection.autoCommit = false
                try {
                    val value = work(connection)
                    connection.commit()
                    return value
                } catch (e: RuntimeException) {
                    connection.rollback()
                    throw e
                } catch (_: SQLException) {
                    connection.rollback()
                    throw AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "database is unavailable")
                }
            }
        } catch (_: SQLException) {
            throw AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "database is unavailable")
        }
    }

    private fun requireDataSource(): DataSource =
        dataSource ?: throw AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "database is unavailable")

    private fun json(value: Any): String = try {
        objectMapper.writeValueAsString(value)
    } catch (_: JsonProcessingException) {
        throw AcademicException("ACADEMIC_SERIALIZATION_FAILED", "result could not be serialized")
    }

    private fun readResult(value: String): AcademicResult = try {
        objectMapper.readValue(value, AcademicResult::class.java)
    } catch (_: Exception) {
        throw AcademicException("ACADEMIC_IDEMPOTENCY_CORRUPT", "stored idempotency result is invalid")
    }

    private fun readMark(value: String): AttendanceView = try {
        objectMapper.readValue(value, AttendanceView::class.java)
    } catch (_: Exception) {
        throw AcademicException("ACADEMIC_IDEMPOTENCY_CORRUPT", "stored idempotency result is invalid")
    }

    private fun hash(value: Any): String = try {
        val bytes = objectMapper.writeValueAsBytes(value)
        val digest = MessageDigest.getInstance("SHA-256")
        HexFormat.of().formatHex(digest.digest(bytes))
    } catch (_: Exception) {
        throw AcademicException("ACADEMIC_SERIALIZATION_FAILED", "intent could not be hashed")
    }

    companion object {
        private val ALLOWED_ATTENDANCE_STATUSES = setOf("PRESENT", "ABSENT", "EXCUSED")

        private fun requireKey(key: String?) {
            if (key == null || key.length < 8 || key.length > 128) {
                throw AcademicException("ACADEMIC_IDEMPOTENCY_KEY_INVALID", "idempotency key is invalid")
            }
        }

        private fun invalid(): AcademicException = AcademicException("ACADEMIC_INVALID_REQUEST", "request is invalid")
    }
}
