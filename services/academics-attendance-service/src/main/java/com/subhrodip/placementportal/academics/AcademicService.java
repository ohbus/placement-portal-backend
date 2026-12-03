package com.subhrodip.placementportal.academics;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.Metrics;
import io.micronaut.data.connection.annotation.Connectable;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.HexFormat;
import java.util.UUID;
import java.security.MessageDigest;

@Singleton
@Connectable
public class AcademicService {
    private final DataSource dataSource;
    private final ObjectMapper objectMapper;

    public AcademicService(DataSource dataSource, ObjectMapper objectMapper) {
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;
    }

    public AcademicResult createYear(Authentication authentication, YearCommand command, String key,
                                     String reason, UUID correlationId) {
        if (command == null || command.institutionId() == null || blank(command.name())
                || command.startsOn() == null || command.endsOn() == null
                || !command.startsOn().isBefore(command.endsOn())) {
            throw invalid();
        }
        AcademicAuthorization.requireInstitution(authentication, command.institutionId(), reason);
        requireKey(key);
        UUID id = UUID.randomUUID();
        return tx(connection -> {
            String intent = hash(command);
            String prior = claim(connection, "academic.year.create", command.institutionId(), key, intent);
            if (prior != null) {
                return readResult(prior);
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "insert into academic_years(year_id,institution_id,name,starts_on,ends_on,state) values(?,?,?,?,?,'ACTIVE')")) {
                statement.setObject(1, id);
                statement.setObject(2, command.institutionId());
                statement.setString(3, command.name().trim());
                statement.setDate(4, Date.valueOf(command.startsOn()));
                statement.setDate(5, Date.valueOf(command.endsOn()));
                statement.executeUpdate();
            }
            audit(connection, authentication, command.institutionId(), "academic.year.create", id, reason, correlationId);
            outbox(connection, command.institutionId(), "academic.year.created", id);
            AcademicResult result = new AcademicResult(id, command.institutionId(), "ACTIVE", Instant.now());
            complete(connection, "academic.year.create", command.institutionId(), key, intent, json(result));
            return result;
        });
    }

    public AcademicResult createCourse(Authentication authentication, CourseCommand command, String key,
                                       String reason, UUID correlationId) {
        if (command == null || command.institutionId() == null || blank(command.code()) || blank(command.name())
                || command.credits() <= 0 || command.credits() > 100) {
            throw invalid();
        }
        AcademicAuthorization.requireInstitution(authentication, command.institutionId(), reason);
        requireKey(key);
        UUID id = UUID.randomUUID();
        return tx(connection -> {
            String intent = hash(command);
            String prior = claim(connection, "academic.course.create", command.institutionId(), key, intent);
            if (prior != null) return readResult(prior);
            try (PreparedStatement statement = connection.prepareStatement(
                    "insert into courses(course_id,institution_id,code,name,credits,prerequisites,state) values(?,?,?,?,?,cast(? as jsonb),'ACTIVE')")) {
                statement.setObject(1, id);
                statement.setObject(2, command.institutionId());
                statement.setString(3, command.code().trim());
                statement.setString(4, command.name().trim());
                statement.setDouble(5, command.credits());
                statement.setString(6, json(command.prerequisites() == null ? List.of() : command.prerequisites()));
                statement.executeUpdate();
            }
            audit(connection, authentication, command.institutionId(), "academic.course.create", id, reason, correlationId);
            outbox(connection, command.institutionId(), "academic.course.created", id);
            AcademicResult result = new AcademicResult(id, command.institutionId(), "ACTIVE", Instant.now());
            complete(connection, "academic.course.create", command.institutionId(), key, intent, json(result));
            return result;
        });
    }

    public AcademicResult createTerm(Authentication authentication, TermCommand command, String key,
                                     String reason, UUID correlationId) {
        if (command == null || command.institutionId() == null || command.yearId() == null || blank(command.name())
                || command.startsOn() == null || command.endsOn() == null
                || !command.startsOn().isBefore(command.endsOn())) {
            throw invalid();
        }
        AcademicAuthorization.requireInstitution(authentication, command.institutionId(), reason);
        requireKey(key);
        UUID id = UUID.randomUUID();
        return tx(connection -> {
            String intent = hash(command);
            String prior = claim(connection, "academic.term.create", command.institutionId(), key, intent);
            if (prior != null) return readResult(prior);
            if (!exists(connection, "select 1 from academic_years where year_id=? and institution_id=? and state='ACTIVE' "
                            + "and starts_on <= ? and ends_on >= ?", command.yearId(), command.institutionId(),
                    Date.valueOf(command.startsOn()), Date.valueOf(command.endsOn()))) {
                throw new AcademicException("ACADEMIC_REFERENCE_INVALID", "academic year is unavailable");
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "insert into terms(term_id,institution_id,year_id,name,starts_on,ends_on,state) values(?,?,?,?,?,?,'ACTIVE')")) {
                statement.setObject(1, id); statement.setObject(2, command.institutionId()); statement.setObject(3, command.yearId());
                statement.setString(4, command.name().trim()); statement.setDate(5, Date.valueOf(command.startsOn()));
                statement.setDate(6, Date.valueOf(command.endsOn())); statement.executeUpdate();
            }
            audit(connection, authentication, command.institutionId(), "academic.term.create", id, reason, correlationId);
            outbox(connection, command.institutionId(), "academic.term.created", id);
            AcademicResult result = new AcademicResult(id, command.institutionId(), "ACTIVE", Instant.now());
            complete(connection, "academic.term.create", command.institutionId(), key, intent, json(result));
            return result;
        });
    }

    public AcademicResult createProgramme(Authentication authentication, ProgrammeCommand command, String key,
                                          String reason, UUID correlationId) {
        if (command == null || command.institutionId() == null || blank(command.code()) || blank(command.name())) throw invalid();
        AcademicAuthorization.requireInstitution(authentication, command.institutionId(), reason);
        requireKey(key);
        UUID id = UUID.randomUUID();
        return tx(connection -> {
            String intent = hash(command);
            String prior = claim(connection, "academic.programme.create", command.institutionId(), key, intent);
            if (prior != null) return readResult(prior);
            try (PreparedStatement statement = connection.prepareStatement(
                    "insert into programmes(programme_id,institution_id,code,name,state) values(?,?,?,?, 'ACTIVE')")) {
                statement.setObject(1, id); statement.setObject(2, command.institutionId());
                statement.setString(3, command.code().trim()); statement.setString(4, command.name().trim()); statement.executeUpdate();
            }
            audit(connection, authentication, command.institutionId(), "academic.programme.create", id, reason, correlationId);
            outbox(connection, command.institutionId(), "academic.programme.created", id);
            AcademicResult result = new AcademicResult(id, command.institutionId(), "ACTIVE", Instant.now());
            complete(connection, "academic.programme.create", command.institutionId(), key, intent, json(result));
            return result;
        });
    }

    public AcademicResult createCurriculum(Authentication authentication, CurriculumCommand command, String key,
                                           String reason, UUID correlationId) {
        if (command == null || command.institutionId() == null || command.programmeId() == null || blank(command.version())) throw invalid();
        AcademicAuthorization.requireInstitution(authentication, command.institutionId(), reason);
        requireKey(key);
        UUID id = UUID.randomUUID();
        return tx(connection -> {
            String intent = hash(command);
            String prior = claim(connection, "academic.curriculum.create", command.institutionId(), key, intent);
            if (prior != null) return readResult(prior);
            if (!exists(connection, "select 1 from programmes where programme_id=? and institution_id=? and state='ACTIVE'",
                    command.programmeId(), command.institutionId())) throw new AcademicException("ACADEMIC_REFERENCE_INVALID", "programme is unavailable");
            try (PreparedStatement statement = connection.prepareStatement(
                    "insert into curricula(curriculum_id,institution_id,programme_id,version,active) values(?,?,?,?,?)")) {
                statement.setObject(1, id); statement.setObject(2, command.institutionId()); statement.setObject(3, command.programmeId());
                statement.setString(4, command.version().trim()); statement.setBoolean(5, command.active()); statement.executeUpdate();
            }
            audit(connection, authentication, command.institutionId(), "academic.curriculum.create", id, reason, correlationId);
            outbox(connection, command.institutionId(), "academic.curriculum.created", id);
            AcademicResult result = new AcademicResult(id, command.institutionId(), command.active() ? "ACTIVE" : "INACTIVE", Instant.now());
            complete(connection, "academic.curriculum.create", command.institutionId(), key, intent, json(result));
            return result;
        });
    }

    public AcademicResult createOffering(Authentication authentication, OfferingCommand command, String key,
                                         String reason, UUID correlationId) {
        if (command == null || command.institutionId() == null || command.termId() == null
                || command.courseId() == null || blank(command.section()) || command.capacity() <= 0
                || command.capacity() > 10000) throw invalid();
        AcademicAuthorization.requireInstitution(authentication, command.institutionId(), reason);
        requireKey(key);
        UUID id = UUID.randomUUID();
        return tx(connection -> {
            String intent = hash(command);
            String prior = claim(connection, "academic.offering.create", command.institutionId(), key, intent);
            if (prior != null) return readResult(prior);
            if (!exists(connection, "select 1 from terms where term_id=? and institution_id=? and state='ACTIVE'", command.termId(), command.institutionId())
                    || !exists(connection, "select 1 from courses where course_id=? and institution_id=? and state='ACTIVE'", command.courseId(), command.institutionId())) {
                throw new AcademicException("ACADEMIC_REFERENCE_INVALID", "term or course is outside institution scope");
            }
            if (command.curriculumId() != null && !exists(connection,
                    "select 1 from curricula where curriculum_id=? and institution_id=? and active=true",
                    command.curriculumId(), command.institutionId())) {
                throw new AcademicException("ACADEMIC_REFERENCE_INVALID", "curriculum is inactive or outside institution scope");
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "insert into offerings(offering_id,institution_id,term_id,course_id,curriculum_id,section,capacity,faculty_subject,state) values(?,?,?,?,?,?,?,?,'OPEN')")) {
                statement.setObject(1, id); statement.setObject(2, command.institutionId());
                statement.setObject(3, command.termId()); statement.setObject(4, command.courseId());
                statement.setObject(5, command.curriculumId()); statement.setString(6, command.section().trim());
                statement.setInt(7, command.capacity()); statement.setString(8, command.facultySubject()); statement.executeUpdate();
            }
            audit(connection, authentication, command.institutionId(), "academic.offering.create", id, reason, correlationId);
            if (command.facultySubject() != null && !command.facultySubject().isBlank()) {
                try (PreparedStatement assignment = connection.prepareStatement(
                        "insert into faculty_assignments(assignment_id,institution_id,offering_id,faculty_subject) values(?,?,?,?)")) {
                    assignment.setObject(1, UUID.randomUUID()); assignment.setObject(2, command.institutionId());
                    assignment.setObject(3, id); assignment.setString(4, command.facultySubject().trim()); assignment.executeUpdate();
                }
            }
            outbox(connection, command.institutionId(), "academic.offering.created", id);
            AcademicResult result = new AcademicResult(id, command.institutionId(), "OPEN", Instant.now());
            complete(connection, "academic.offering.create", command.institutionId(), key, intent, json(result));
            return result;
        });
    }

    public AcademicResult register(Authentication authentication, RegistrationCommand command, String key,
                                   String reason, UUID correlationId) {
        if (command == null || command.institutionId() == null || command.studentId() == null || command.offeringId() == null) throw invalid();
        AcademicAuthorization.requireRegistration(authentication, command.institutionId(), command.studentId(), reason);
        requireKey(key);
        UUID id = UUID.randomUUID();
        return tx(connection -> {
            String intent = hash(command);
            String prior = claim(connection, "academic.registration.create", command.institutionId(), key, intent);
            if (prior != null) return readResult(prior);
            try (PreparedStatement lock = connection.prepareStatement(
                    "select o.capacity,o.state,c.prerequisites from offerings o join courses c on c.course_id=o.course_id "
                            + "join terms t on t.term_id=o.term_id and t.institution_id=o.institution_id "
                            + "where o.offering_id=? and o.institution_id=? and t.state='ACTIVE' for update")) {
                lock.setObject(1, command.offeringId()); lock.setObject(2, command.institutionId());
                try (ResultSet rs = lock.executeQuery()) {
                    if (!rs.next() || !"OPEN".equals(rs.getString("state"))) throw new AcademicException("REGISTRATION_OFFERING_INVALID", "offering is not open");
                    int capacity = rs.getInt("capacity");
                    if (count(connection, "select count(*) from registrations where offering_id=? and institution_id=? and state='ACTIVE'", command.offeringId(), command.institutionId()) >= capacity) {
                        auditRejection(authentication, command.institutionId(), "academic.registration.create",
                                command.offeringId(), reason, correlationId);
                        Metrics.counter("placementportal_academics_registration_total", "outcome", "rejected_capacity").increment();
                        throw new AcademicException("REGISTRATION_CAPACITY_EXCEEDED", "offering capacity is exhausted");
                    }
                    verifyPrerequisites(connection, command, rs.getString("prerequisites"));
                }
            }
            if (exists(connection, "select 1 from registrations where offering_id=? and institution_id=? and student_id=?", command.offeringId(), command.institutionId(), command.studentId())) throw new AcademicException("REGISTRATION_DUPLICATE", "student is already registered");
            try (PreparedStatement statement = connection.prepareStatement("insert into registrations(registration_id,institution_id,student_id,offering_id,state,created_at) values(?,?,?,?,'ACTIVE',?)")) {
                statement.setObject(1, id); statement.setObject(2, command.institutionId()); statement.setObject(3, command.studentId()); statement.setObject(4, command.offeringId()); statement.setTimestamp(5, Timestamp.from(Instant.now())); statement.executeUpdate();
            }
            audit(connection, authentication, command.institutionId(), "academic.registration.create", id, reason, correlationId);
            outbox(connection, command.institutionId(), "academic.registration.created", id);
            Metrics.counter("placementportal_academics_registration_total", "outcome", "created").increment();
            AcademicResult result = new AcademicResult(id, command.institutionId(), "ACTIVE", Instant.now());
            complete(connection, "academic.registration.create", command.institutionId(), key, intent, json(result));
            return result;
        });
    }

    public AcademicResult createSession(Authentication authentication, SessionCommand command, String key,
                                        String reason, UUID correlationId) {
        if (command == null || command.institutionId() == null || command.offeringId() == null || command.sessionDate() == null) throw invalid();
        AcademicAuthorization.requireFaculty(authentication, command.institutionId(), facultyFor(command.offeringId(), command.institutionId()));
        requireKey(key);
        UUID id = UUID.randomUUID();
        return tx(connection -> {
            String intent = hash(command);
            String prior = claim(connection, "attendance.session.create", command.institutionId(), key, intent);
            if (prior != null) return readResult(prior);
            if (!exists(connection, "select 1 from offerings o join terms t on t.term_id=o.term_id and t.institution_id=o.institution_id "
                    + "where o.offering_id=? and o.institution_id=? and o.state='OPEN' and t.state='ACTIVE' "
                    + "and ? between t.starts_on and t.ends_on", command.offeringId(), command.institutionId(), Date.valueOf(command.sessionDate()))) {
                throw new AcademicException("ATTENDANCE_CONTEXT_INVALID", "session date is outside the active academic term");
            }
            try (PreparedStatement statement = connection.prepareStatement("insert into attendance_sessions(session_id,institution_id,offering_id,session_date,created_at) values(?,?,?,?,?)")) {
                statement.setObject(1, id); statement.setObject(2, command.institutionId()); statement.setObject(3, command.offeringId()); statement.setDate(4, Date.valueOf(command.sessionDate())); statement.setTimestamp(5, Timestamp.from(Instant.now())); statement.executeUpdate();
            }
            audit(connection, authentication, command.institutionId(), "attendance.session.create", id, reason, correlationId);
            outbox(connection, command.institutionId(), "attendance.session.created", id);
            AcademicResult result = new AcademicResult(id, command.institutionId(), "OPEN", Instant.now());
            complete(connection, "attendance.session.create", command.institutionId(), key, intent, json(result));
            return result;
        });
    }

    public AttendanceView mark(Authentication authentication, MarkCommand command, String key, String reason, UUID correlationId) {
        if (command == null || command.institutionId() == null || command.sessionId() == null || command.studentId() == null || command.status() == null || !List.of("PRESENT", "ABSENT", "EXCUSED").contains(command.status())) throw invalid();
        requireKey(key);
        AcademicAuthorization.requireFaculty(authentication, command.institutionId(), facultyForSession(command.sessionId(), command.institutionId()));
        return tx(connection -> {
            String intent = hash(command);
            String prior = claim(connection, "attendance.mark", command.institutionId(), key, intent);
            if (prior != null) return readMark(prior);
            UUID markId = UUID.randomUUID();
            if (!exists(connection, "select 1 from attendance_sessions where session_id=? and institution_id=? and locked_at is null", command.sessionId(), command.institutionId())) throw new AcademicException("ATTENDANCE_SESSION_LOCKED", "session is locked or unavailable");
            if (!exists(connection, "select 1 from registrations r join attendance_sessions s on s.offering_id=r.offering_id where r.student_id=? and r.institution_id=? and s.session_id=? and r.state='ACTIVE'", command.studentId(), command.institutionId(), command.sessionId())) throw new AcademicException("ATTENDANCE_STUDENT_INVALID", "student is not registered");
            try (PreparedStatement statement = connection.prepareStatement("insert into attendance_marks(mark_id,institution_id,session_id,student_id,status,updated_at) values(?,?,?,?,?,?) on conflict (institution_id,session_id,student_id) do update set status=excluded.status,version=attendance_marks.version+1,updated_at=excluded.updated_at returning mark_id,version")) {
                statement.setObject(1, markId); statement.setObject(2, command.institutionId()); statement.setObject(3, command.sessionId()); statement.setObject(4, command.studentId()); statement.setString(5, command.status()); statement.setTimestamp(6, Timestamp.from(Instant.now()));
                try (ResultSet rs = statement.executeQuery()) {
                    if (!rs.next()) throw new AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "attendance mark was not stored");
                    markId = rs.getObject("mark_id", UUID.class);
                }
            }
            audit(connection, authentication, command.institutionId(), "attendance.mark", markId, reason, correlationId);
            outbox(connection, command.institutionId(), "attendance.marked", markId);
            Metrics.counter("placementportal_academics_attendance_total", "outcome", command.status().toLowerCase()).increment();
            AttendanceView result = new AttendanceView(markId, command.institutionId(), command.sessionId(), command.studentId(), command.status(), 1);
            complete(connection, "attendance.mark", command.institutionId(), key, intent, json(result));
            return result;
        });
    }

    public AttendanceView correct(Authentication authentication, CorrectionCommand command, String key, String reason, UUID correlationId) {
        if (command == null || command.institutionId() == null || command.markId() == null || blank(command.reason()) || command.status() == null || !List.of("PRESENT", "ABSENT", "EXCUSED").contains(command.status())) throw invalid();
        AcademicAuthorization.requireCorrectionAuthority(authentication, command.institutionId(), reason == null ? command.reason() : reason);
        requireKey(key);
        return tx(connection -> {
            String intent = hash(command);
            String prior = claim(connection, "attendance.correct", command.institutionId(), key, intent);
            if (prior != null) return readMark(prior);
            UUID markId = command.markId(); String student = authentication.getName(); String old; int version; UUID sessionId; UUID studentId;
            try (PreparedStatement query = connection.prepareStatement("select status,session_id,student_id,version from attendance_marks where mark_id=? and institution_id=? for update")) {
                query.setObject(1, markId); query.setObject(2, command.institutionId());
                try (ResultSet rs = query.executeQuery()) { if (!rs.next()) throw new AcademicException("ATTENDANCE_MARK_NOT_FOUND", "attendance mark is unavailable"); old = rs.getString("status"); sessionId = rs.getObject("session_id", UUID.class); studentId = rs.getObject("student_id", UUID.class); version = rs.getInt("version") + 1; }
            }
            try (PreparedStatement lock = connection.prepareStatement(
                    "select 1 from attendance_sessions where session_id=? and institution_id=? and locked_at is not null for update")) {
                lock.setObject(1, sessionId); lock.setObject(2, command.institutionId());
                try (ResultSet rs = lock.executeQuery()) {
                    if (!rs.next()) throw new AcademicException("ATTENDANCE_SESSION_LOCKED", "attendance session must be locked before correction");
                }
            }
            try (PreparedStatement update = connection.prepareStatement("update attendance_marks set status=?,version=version+1,updated_at=? where mark_id=? and institution_id=?")) {
                update.setString(1, command.status()); update.setTimestamp(2, Timestamp.from(Instant.now())); update.setObject(3, markId); update.setObject(4, command.institutionId()); update.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement("insert into attendance_corrections(correction_id,institution_id,mark_id,previous_status,corrected_status,reason,actor_subject,created_at) values(?,?,?,?,?,?,?,?)")) {
                insert.setObject(1, UUID.randomUUID()); insert.setObject(2, command.institutionId()); insert.setObject(3, markId); insert.setString(4, old); insert.setString(5, command.status()); insert.setString(6, command.reason()); insert.setString(7, student); insert.setTimestamp(8, Timestamp.from(Instant.now())); insert.executeUpdate();
            }
            audit(connection, authentication, command.institutionId(), "attendance.correct", markId, command.reason(), correlationId);
            outbox(connection, command.institutionId(), "attendance.corrected", markId);
            Metrics.counter("placementportal_academics_attendance_correction_total").increment();
            AttendanceView result = new AttendanceView(markId, command.institutionId(), sessionId, studentId, command.status(), version);
            complete(connection, "attendance.correct", command.institutionId(), key, intent, json(result)); return result;
        });
    }

    public AcademicResult lockSession(Authentication authentication, UUID institutionId, UUID sessionId,
                                      String key, String reason, UUID correlationId) {
        if (institutionId == null || sessionId == null) throw invalid();
        AcademicAuthorization.requireInstitution(authentication, institutionId, reason);
        requireKey(key);
        return tx(connection -> {
            String intent = hash(List.of(institutionId, sessionId));
            String prior = claim(connection, "attendance.session.lock", institutionId, key, intent);
            if (prior != null) return readResult(prior);
            try (PreparedStatement statement = connection.prepareStatement(
                    "update attendance_sessions set locked_at=? where session_id=? and institution_id=? and locked_at is null")) {
                statement.setTimestamp(1, Timestamp.from(Instant.now())); statement.setObject(2, sessionId); statement.setObject(3, institutionId);
                if (statement.executeUpdate() != 1) throw new AcademicException("ATTENDANCE_SESSION_LOCKED", "session is unavailable or already locked");
            }
            audit(connection, authentication, institutionId, "attendance.session.lock", sessionId, reason, correlationId);
            outbox(connection, institutionId, "attendance.session.locked", sessionId);
            AcademicResult result = new AcademicResult(sessionId, institutionId, "LOCKED", Instant.now());
            complete(connection, "attendance.session.lock", institutionId, key, intent, json(result));
            return result;
        });
    }

    public long shortage(Authentication authentication, UUID institutionId, UUID studentId, String reason) {
        AcademicAuthorization.requireInstitution(authentication, institutionId, reason);
        if (studentId == null) throw invalid();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "select count(*) from attendance_marks m where m.institution_id=? and m.student_id=? and m.status='ABSENT'")) {
            statement.setObject(1, institutionId);
            statement.setObject(2, studentId);
            try (ResultSet rs = statement.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "database is unavailable");
        }
    }

    public AttendanceReport shortageReport(Authentication authentication, UUID institutionId, UUID studentId,
                                           String reason, AttendancePolicy policy) {
        AcademicAuthorization.requireInstitution(authentication, institutionId, reason);
        if (studentId == null || policy == null) throw invalid();
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "select count(*) as total, count(*) filter (where m.status='PRESENT') as attended, "
                        + "count(*) filter (where m.status='ABSENT') as absent "
                        + "from attendance_marks m join attendance_sessions s on s.session_id=m.session_id "
                        + "where m.institution_id=? and m.student_id=? and s.session_date >= current_date - (? * interval '1 day')")) {
            statement.setObject(1, institutionId); statement.setObject(2, studentId); statement.setInt(3, policy.windowDays());
            try (ResultSet rs = statement.executeQuery()) {
                rs.next();
                long total = rs.getLong("total");
                long attended = rs.getLong("attended");
                long absent = rs.getLong("absent");
                int percent = total == 0 ? 100 : (int) Math.round(attended * 100.0 / total);
                return new AttendanceReport(total, attended, absent, percent, percent < policy.minimumAttendancePercent());
            }
        } catch (SQLException e) { throw new AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "database is unavailable"); }
    }

    private String facultyFor(UUID offeringId, UUID institutionId) {
        return lookup("select faculty_subject from offerings where offering_id=? and institution_id=? "
                + "and exists (select 1 from faculty_assignments where offering_id=offerings.offering_id "
                + "and institution_id=offerings.institution_id and active=true)", offeringId, institutionId);
    }
    private String facultyForSession(UUID sessionId, UUID institutionId) {
        return lookup("select o.faculty_subject from attendance_sessions s join offerings o on o.offering_id=s.offering_id "
                + "where s.session_id=? and s.institution_id=? and exists (select 1 from faculty_assignments a "
                + "where a.offering_id=o.offering_id and a.institution_id=o.institution_id and a.active=true)", sessionId, institutionId);
    }
    private String lookup(String sql, UUID id, UUID institutionId) { try (Connection c=dataSource.getConnection(); PreparedStatement p=c.prepareStatement(sql)) { p.setObject(1,id); p.setObject(2,institutionId); try(ResultSet r=p.executeQuery()){ if(!r.next()) throw new AcademicException("ACADEMIC_SCOPE_DENIED","academic reference is unavailable"); return r.getString(1); } } catch(SQLException e){ throw new AcademicException("ACADEMIC_DATABASE_UNAVAILABLE","database is unavailable"); } }
    private boolean exists(Connection c, String sql, Object... args) throws SQLException { try(PreparedStatement p=c.prepareStatement(sql)){ for(int i=0;i<args.length;i++) p.setObject(i+1,args[i]); try(ResultSet r=p.executeQuery()){ return r.next(); } } }
    private long count(Connection c, String sql, Object... args) throws SQLException { try(PreparedStatement p=c.prepareStatement(sql)){ for(int i=0;i<args.length;i++) p.setObject(i+1,args[i]); try(ResultSet r=p.executeQuery()){ r.next(); return r.getLong(1); } } }
    private void verifyPrerequisites(Connection c, RegistrationCommand command, String prerequisites) throws SQLException {
        try {
            JsonNode values = objectMapper.readTree(prerequisites == null ? "[]" : prerequisites);
            for (JsonNode value : values) {
                UUID prerequisite = UUID.fromString(value.asText());
                if (!exists(c, "select 1 from registrations r join offerings o on o.offering_id=r.offering_id "
                                + "where r.institution_id=? and r.student_id=? and o.course_id=? and r.state='ACTIVE'",
                        command.institutionId(), command.studentId(), prerequisite)) {
                    throw new AcademicException("REGISTRATION_PREREQUISITE_MISSING", "a course prerequisite is not satisfied");
                }
            }
        } catch (IllegalArgumentException | JsonProcessingException exception) {
            throw new AcademicException("ACADEMIC_REFERENCE_INVALID", "course prerequisites are invalid");
        }
    }
    private void audit(Connection c, Authentication a, UUID institutionId, String operation, UUID target, String reason, UUID correlation) throws SQLException { try(PreparedStatement p=c.prepareStatement("insert into academic_audit(audit_id,institution_id,operation,target_id,outcome,actor_subject,reason,correlation_id,created_at) values(?,?,?,?,?,?,?,?,?)")){ p.setObject(1,UUID.randomUUID());p.setObject(2,institutionId);p.setString(3,operation);p.setObject(4,target);p.setString(5,"SUCCESS");p.setString(6,a.getName());p.setString(7,reason);p.setObject(8,correlation == null ? UUID.randomUUID() : correlation);p.setTimestamp(9,Timestamp.from(Instant.now()));p.executeUpdate(); } }
    private void auditRejection(Authentication a, UUID institutionId, String operation, UUID target,
                                String reason, UUID correlation) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            auditOutcome(c, a, institutionId, operation, target, "REJECTED", reason, correlation);
            c.commit();
        } catch (SQLException e) {
            throw new AcademicException("ACADEMIC_DATABASE_UNAVAILABLE", "database is unavailable");
        }
    }
    private void auditOutcome(Connection c, Authentication a, UUID institutionId, String operation,
                              UUID target, String outcome, String reason, UUID correlation) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("insert into academic_audit(audit_id,institution_id,operation,target_id,outcome,actor_subject,reason,correlation_id,created_at) values(?,?,?,?,?,?,?,?,?)")) {
            p.setObject(1, UUID.randomUUID());
            p.setObject(2, institutionId);
            p.setString(3, operation);
            p.setObject(4, target);
            p.setString(5, outcome);
            p.setString(6, a.getName());
            p.setString(7, reason);
            p.setObject(8, correlation == null ? UUID.randomUUID() : correlation);
            p.setTimestamp(9, Timestamp.from(Instant.now()));
            p.executeUpdate();
        }
    }
    private void outbox(Connection c, UUID institutionId, String eventType, UUID aggregateId) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("insert into academic_outbox(event_id,institution_id,event_type,aggregate_id,payload,created_at) values(?,?,?,?,cast(? as jsonb),?)")) {
            UUID eventId = UUID.randomUUID();
            p.setObject(1, eventId); p.setObject(2, institutionId); p.setString(3, eventType); p.setObject(4, aggregateId);
            p.setString(5, "{\"event_id\":\"" + eventId + "\",\"type\":\"" + eventType
                    + "\",\"institution_id\":\"" + institutionId + "\",\"aggregate_id\":\"" + aggregateId + "\"}");
            p.setTimestamp(6, Timestamp.from(Instant.now())); p.executeUpdate();
        }
    }
    private String claim(Connection c,String operation,UUID institutionId,String key,String intent) throws SQLException { try(PreparedStatement p=c.prepareStatement("insert into academic_idempotency(operation,institution_id,idempotency_key,intent_hash,result_json,created_at) values(?,?,?,?, '{}'::jsonb,?) on conflict do nothing")){p.setString(1,operation);p.setObject(2,institutionId);p.setString(3,key);p.setString(4,intent);p.setTimestamp(5,Timestamp.from(Instant.now()));if(p.executeUpdate()==1)return null;} try(PreparedStatement p=c.prepareStatement("select intent_hash,result_json::text from academic_idempotency where operation=? and institution_id=? and idempotency_key=?")){p.setString(1,operation);p.setObject(2,institutionId);p.setString(3,key);try(ResultSet r=p.executeQuery()){if(!r.next())throw new AcademicException("ACADEMIC_DATABASE_UNAVAILABLE","idempotency record unavailable");if(!intent.equals(r.getString(1)))throw new AcademicException("ACADEMIC_IDEMPOTENCY_CONFLICT","idempotency key was reused with different intent");String result=r.getString(2);if("{}".equals(result))throw new AcademicException("ACADEMIC_IDEMPOTENCY_IN_PROGRESS","idempotent operation is still in progress");return result;}} }
    private void complete(Connection c,String op,UUID institution,String key,String intent,String result) throws SQLException {try(PreparedStatement p=c.prepareStatement("update academic_idempotency set result_json=cast(? as jsonb) where operation=? and institution_id=? and idempotency_key=? and intent_hash=?")){p.setString(1,result);p.setString(2,op);p.setObject(3,institution);p.setString(4,key);p.setString(5,intent);p.executeUpdate();}}
    private <T> T tx(Work<T> work) { try(Connection c=dataSource.getConnection()){c.setAutoCommit(false);try{T v=work.run(c);c.commit();return v;}catch(RuntimeException|SQLException e){c.rollback();if(e instanceof RuntimeException r)throw r;throw new AcademicException("ACADEMIC_DATABASE_UNAVAILABLE","database is unavailable");}}catch(SQLException e){throw new AcademicException("ACADEMIC_DATABASE_UNAVAILABLE","database is unavailable");} }
    private String json(Object value){try{return objectMapper.writeValueAsString(value);}catch(JsonProcessingException e){throw new AcademicException("ACADEMIC_SERIALIZATION_FAILED","result could not be serialized");}}
    private AcademicResult readResult(String value){try{return objectMapper.readValue(value,AcademicResult.class);}catch(Exception e){throw new AcademicException("ACADEMIC_IDEMPOTENCY_CORRUPT","stored idempotency result is invalid");}}
    private AttendanceView readMark(String value){try{return objectMapper.readValue(value,AttendanceView.class);}catch(Exception e){throw new AcademicException("ACADEMIC_IDEMPOTENCY_CORRUPT","stored idempotency result is invalid");}}
    private String hash(Object value){try{byte[] bytes=objectMapper.writeValueAsBytes(value);var digest=MessageDigest.getInstance("SHA-256");return HexFormat.of().formatHex(digest.digest(bytes));}catch(Exception e){throw new AcademicException("ACADEMIC_SERIALIZATION_FAILED","intent could not be hashed");}}
    private static boolean blank(String value){return value==null||value.isBlank();}
    private static void requireKey(String key){if(key==null||key.length()<8||key.length()>128)throw new AcademicException("ACADEMIC_IDEMPOTENCY_KEY_INVALID","idempotency key is invalid");}
    private static AcademicException invalid(){return new AcademicException("ACADEMIC_INVALID_REQUEST","request is invalid");}
    @FunctionalInterface private interface Work<T>{T run(Connection connection) throws SQLException;}
}
