package com.subhrodip.placementportal.assessment;

import io.micrometer.core.instrument.Metrics;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Singleton
public class AssessmentService {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private final DataSource dataSource;

    public AssessmentService(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public UUID createScheme(Authentication authentication, AssessmentSchemeCommand command,
                             String idempotencyKey) {
        validateScheme(command);
        AssessmentAuthorization.requireOperator(authentication, command.institutionId(), command.reason());
        requireKey(idempotencyKey);
        UUID schemeId = UUID.randomUUID();
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                UUID prior = claim(connection, "assessment.scheme.create", command.institutionId(),
                        idempotencyKey, command.toString());
                if (prior != null) {
                    connection.commit();
                    return prior;
                }
                execute(connection, "insert into assessment_schemes(scheme_id,institution_id,name,pass_mark,max_mark,state,created_at) values (?,?,?,?,?,'ACTIVE',now())",
                        schemeId, command.institutionId(), command.name().trim(), command.passMark(), command.maxMark());
                for (ComponentWeight component : normalizedComponents(command)) {
                    execute(connection, "insert into assessment_scheme_components(scheme_id,component_name,weight) values (?,?,?)",
                            schemeId, component.name().trim(), component.weight());
                }
                record(connection, authentication, command.institutionId(), schemeId,
                        "assessment.scheme.create", command.reason(), "SCHEME_CREATED");
                complete(connection, "assessment.scheme.create", command.institutionId(), idempotencyKey, schemeId);
                connection.commit();
                return schemeId;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection);
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AssessmentException(AssessmentError.DATABASE_UNAVAILABLE);
        }
    }

    public UUID createExamination(Authentication authentication, ExaminationCommand command,
                                  String idempotencyKey) {
        validateExamination(command);
        AssessmentAuthorization.requireOperator(authentication, command.institutionId(), command.reason());
        requireKey(idempotencyKey);
        UUID examinationId = UUID.randomUUID();
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                UUID prior = claim(connection, "assessment.examination.create", command.institutionId(),
                        idempotencyKey, command.toString());
                if (prior != null) {
                    connection.commit();
                    return prior;
                }
                ensureScheme(connection, command.schemeId(), command.institutionId());
                execute(connection, "insert into examinations(examination_id,institution_id,scheme_id,course_id,term_id,starts_at,state,created_at) values (?,?,?,?,?,?,'OPEN',now())",
                        examinationId, command.institutionId(), command.schemeId(), command.courseId(),
                        command.termId(), Timestamp.from(command.startsAt()));
                record(connection, authentication, command.institutionId(), examinationId,
                        "assessment.examination.create", command.reason(), "EXAMINATION_CREATED");
                complete(connection, "assessment.examination.create", command.institutionId(), idempotencyKey, examinationId);
                connection.commit();
                return examinationId;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection);
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AssessmentException(AssessmentError.DATABASE_UNAVAILABLE);
        }
    }

    public UUID recordMark(Authentication authentication, MarkCommand command, String idempotencyKey) {
        validateMark(command);
        AssessmentAuthorization.requireOperator(authentication, command.institutionId(), command.reason());
        requireKey(idempotencyKey);
        UUID markId = UUID.randomUUID();
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                UUID prior = claim(connection, "assessment.mark.record", command.institutionId(),
                        idempotencyKey, command.toString());
                if (prior != null) {
                    connection.commit();
                    return prior;
                }
                ensureExam(connection, command.examinationId(), command.institutionId());
                BigDecimal weightedMark = weightedMark(connection, command.institutionId(), command.examinationId(),
                        command.mark(), command.componentMarks());
                execute(connection, "insert into marks(mark_id,institution_id,examination_id,student_id,mark,state,created_at) values (?,?,?,?,?,'ENTERED',now())",
                        markId, command.institutionId(), command.examinationId(), command.studentId(), weightedMark);
                record(connection, authentication, command.institutionId(), markId,
                        "assessment.mark.record", command.reason(), "MARK_ENTERED");
                complete(connection, "assessment.mark.record", command.institutionId(), idempotencyKey, markId);
                connection.commit();
                Metrics.counter("assessment.operations", "operation", "mark", "outcome", "entered").increment();
                return markId;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection);
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AssessmentException(AssessmentError.DATABASE_UNAVAILABLE);
        }
    }

    public UUID advanceMark(Authentication authentication, UUID institutionId, UUID examinationId,
                            UUID studentId, String targetState, String idempotencyKey, String reason) {
        if (institutionId == null || examinationId == null || studentId == null || targetState == null
                || !isWorkflowState(targetState)) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
        AssessmentAuthorization.requireWorkflowRole(authentication, institutionId, reason, targetState);
        requireKey(idempotencyKey);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                String operation = "assessment.mark." + targetState.toLowerCase();
                UUID prior = claim(connection, operation, institutionId, idempotencyKey,
                        examinationId + ":" + studentId + ":" + targetState);
                if (prior != null) {
                    connection.commit();
                    return prior;
                }
                MarkState current = latestMark(connection, institutionId, examinationId, studentId);
                if (current == null || !canAdvance(current.state(), targetState)) {
                    throw new AssessmentException(AssessmentError.PUBLICATION_BLOCKED);
                }
                execute(connection, "update marks set state=? where mark_id=? and institution_id=?",
                        targetState, current.markId(), institutionId);
                record(connection, authentication, institutionId, current.markId(), operation, reason,
                        "MARK_" + targetState);
                complete(connection, operation, institutionId, idempotencyKey, current.markId());
                connection.commit();
                Metrics.counter("assessment.operations", "operation", "mark_" + targetState.toLowerCase(Locale.ROOT),
                        "outcome", "advanced").increment();
                return current.markId();
            } catch (SQLException | RuntimeException exception) {
                rollback(connection);
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AssessmentException(AssessmentError.DATABASE_UNAVAILABLE);
        }
    }

    public ResultView publish(Authentication authentication, UUID institutionId, UUID examinationId,
                              UUID studentId, String idempotencyKey, String reason) {
        return publish(authentication, institutionId, examinationId, studentId, idempotencyKey, reason, null, null);
    }

    public ResultView publish(Authentication authentication, UUID institutionId, UUID examinationId,
                              UUID studentId, String idempotencyKey, String reason,
                              String correlationId, String traceparent) {
        if (institutionId == null || examinationId == null || studentId == null) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
        TraceContext context = traceContext(correlationId, traceparent);
        AssessmentAuthorization.requireOperator(authentication, institutionId, reason);
        AssessmentAuthorization.requireMfa(authentication);
        requireKey(idempotencyKey);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                UUID prior = claim(connection, "assessment.result.publish", institutionId,
                        idempotencyKey, examinationId + ":" + studentId);
                if (prior != null) {
                    ResultView result = loadResult(connection, prior, institutionId);
                    connection.commit();
                    return result;
                }
                MarkData mark = loadMarks(connection, institutionId, examinationId, studentId);
                if (mark == null || !"APPROVED".equals(mark.state())) {
                    throw new AssessmentException(AssessmentError.PUBLICATION_BLOCKED);
                }
                ResultView result = insertPublished(connection, authentication, institutionId, examinationId,
                        studentId, mark, null, reason, context);
                complete(connection, "assessment.result.publish", institutionId, idempotencyKey, result.resultId());
                connection.commit();
                Metrics.counter("assessment.operations", "operation", "result_publish", "outcome", "published").increment();
                return result;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection);
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AssessmentException(AssessmentError.DATABASE_UNAVAILABLE);
        }
    }

    public ResultView correctPublished(Authentication authentication, UUID institutionId, UUID resultId,
                                       BigDecimal correctedMark, String idempotencyKey, String reason) {
        return correctPublished(authentication, institutionId, resultId, correctedMark, idempotencyKey, reason, null, null);
    }

    public ResultView correctPublished(Authentication authentication, UUID institutionId, UUID resultId,
                                       BigDecimal correctedMark, String idempotencyKey, String reason,
                                       String correlationId, String traceparent) {
        if (institutionId == null || resultId == null || correctedMark == null) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
        TraceContext context = traceContext(correlationId, traceparent);
        AssessmentAuthorization.requireAuthority(authentication, institutionId, reason);
        AssessmentAuthorization.requireMfa(authentication);
        requireKey(idempotencyKey);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                UUID prior = claim(connection, "assessment.result.correct", institutionId, idempotencyKey,
                        resultId + ":" + correctedMark);
                if (prior != null) {
                    ResultView result = loadResult(connection, prior, institutionId);
                    connection.commit();
                    return result;
                }
                ResultView previous = loadResult(connection, resultId, institutionId);
                if (!"PUBLISHED".equals(previous.state())) {
                    throw new AssessmentException(AssessmentError.PUBLICATION_BLOCKED);
                }
                MarkData scheme = loadSchemeForResult(connection, previous);
                if (correctedMark.signum() < 0 || correctedMark.compareTo(scheme.maxMark()) > 0) {
                    throw new AssessmentException(AssessmentError.INVALID_REQUEST);
                }
                ResultView result = insertPublished(connection, authentication, institutionId,
                        previous.examinationId(), previous.studentId(),
                        new MarkData(null, correctedMark, "APPROVED", scheme.passMark(), scheme.maxMark()),
                        previous.resultId(), reason, context);
                complete(connection, "assessment.result.correct", institutionId, idempotencyKey, result.resultId());
                connection.commit();
                Metrics.counter("assessment.operations", "operation", "result_correct", "outcome", "corrected").increment();
                return result;
            } catch (SQLException | RuntimeException exception) {
                rollback(connection);
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AssessmentException(AssessmentError.DATABASE_UNAVAILABLE);
        }
    }

    public TranscriptView generateTranscript(Authentication authentication, UUID institutionId, UUID studentId,
                                             String idempotencyKey, String reason) {
        return generateTranscript(authentication, institutionId, studentId, idempotencyKey, reason, null, null);
    }

    public TranscriptView generateTranscript(Authentication authentication, UUID institutionId, UUID studentId,
                                             String idempotencyKey, String reason,
                                             String correlationId, String traceparent) {
        if (institutionId == null || studentId == null) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
        TraceContext context = traceContext(correlationId, traceparent);
        AssessmentAuthorization.requireOperator(authentication, institutionId, reason);
        requireKey(idempotencyKey);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                UUID prior = claim(connection, "assessment.transcript.generate", institutionId,
                        idempotencyKey, studentId.toString());
                if (prior != null) {
                    TranscriptView view = loadTranscript(connection, prior, institutionId);
                    connection.commit();
                    return view;
                }
                UUID resultVersionId = latestPublished(connection, institutionId, studentId);
                if (resultVersionId == null) {
                    throw new AssessmentException(AssessmentError.TRANSCRIPT_UNAVAILABLE);
                }
                TranscriptView existing = existingTranscript(connection, institutionId, studentId, resultVersionId);
                if (existing != null) {
                    connection.commit();
                    return existing;
                }
                UUID transcriptId = UUID.randomUUID();
                Instant expiresAt = Instant.now().plusSeconds(300);
                String reference = "private://transcripts/" + transcriptId;
                Savepoint transcriptInsert = connection.setSavepoint();
                try {
                    execute(connection, "insert into transcript_documents(transcript_id,institution_id,student_id,result_version_id,document_reference,expires_at,created_at) values (?,?,?,?,?,?,now())",
                            transcriptId, institutionId, studentId, resultVersionId, reference, Timestamp.from(expiresAt));
                } catch (SQLException exception) {
                    if (!"23505".equals(exception.getSQLState())) throw exception;
                    connection.rollback(transcriptInsert);
                    TranscriptView concurrent = existingTranscript(connection, institutionId, studentId, resultVersionId);
                    if (concurrent == null) throw exception;
                    complete(connection, "assessment.transcript.generate", institutionId, idempotencyKey,
                            concurrent.transcriptId());
                    connection.commit();
                    return concurrent;
                }
                recordTranscript(connection, authentication, institutionId, transcriptId, studentId, resultVersionId,
                        reference, "assessment.transcript.generate", reason, context);
                complete(connection, "assessment.transcript.generate", institutionId, idempotencyKey, transcriptId);
                connection.commit();
                Metrics.counter("assessment.operations", "operation", "transcript_generate", "outcome", "created").increment();
                return new TranscriptView(transcriptId, institutionId, studentId, resultVersionId, reference, expiresAt);
            } catch (SQLException | RuntimeException exception) {
                rollback(connection);
                throw exception;
            }
        } catch (SQLException exception) {
            throw new AssessmentException(AssessmentError.DATABASE_UNAVAILABLE);
        }
    }

    public TranscriptView getTranscript(Authentication authentication, UUID institutionId, UUID transcriptId,
                                        String reason) {
        if (institutionId == null || transcriptId == null) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
        AssessmentAuthorization.requireOperator(authentication, institutionId, reason);
        try (Connection connection = dataSource.getConnection()) {
            TranscriptView transcript = loadTranscript(connection, transcriptId, institutionId);
            if (!transcript.expiresAt().isAfter(Instant.now())) {
                throw new AssessmentException(AssessmentError.TRANSCRIPT_UNAVAILABLE);
            }
            Metrics.counter("assessment.operations", "operation", "transcript_get", "outcome", "served").increment();
            return transcript;
        } catch (SQLException exception) {
            throw new AssessmentException(AssessmentError.DATABASE_UNAVAILABLE);
        }
    }

    public ResultView getResult(Authentication authentication, UUID institutionId, UUID resultId, String reason) {
        if (institutionId == null || resultId == null) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
        AssessmentAuthorization.requireOperator(authentication, institutionId, reason);
        try (Connection connection = dataSource.getConnection()) {
            return loadResult(connection, resultId, institutionId);
        } catch (SQLException exception) {
            throw new AssessmentException(AssessmentError.DATABASE_UNAVAILABLE);
        }
    }

    public static String grade(BigDecimal mark, BigDecimal passMark, BigDecimal maxMark) {
        if (mark == null || passMark == null || maxMark == null || maxMark.signum() <= 0
                || mark.signum() < 0 || mark.compareTo(maxMark) > 0 || passMark.signum() < 0
                || passMark.compareTo(maxMark) > 0) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
        BigDecimal percentage = mark.multiply(HUNDRED).divide(maxMark, 4, RoundingMode.HALF_UP);
        BigDecimal passPercentage = passMark.multiply(HUNDRED).divide(maxMark, 4, RoundingMode.HALF_UP);
        if (percentage.compareTo(passPercentage) < 0) return "F";
        if (percentage.compareTo(BigDecimal.valueOf(90)) >= 0) return "A";
        if (percentage.compareTo(BigDecimal.valueOf(80)) >= 0) return "B";
        if (percentage.compareTo(BigDecimal.valueOf(70)) >= 0) return "C";
        if (percentage.compareTo(BigDecimal.valueOf(60)) >= 0) return "D";
        return "E";
    }

    public static BigDecimal gradePoint(String grade) {
        if (grade == null) throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        return switch (grade) {
            case "A" -> BigDecimal.TEN;
            case "B" -> BigDecimal.valueOf(8);
            case "C" -> BigDecimal.valueOf(7);
            case "D" -> BigDecimal.valueOf(6);
            case "E" -> BigDecimal.valueOf(5);
            case "F" -> BigDecimal.ZERO;
            default -> throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        };
    }

    private ResultView insertPublished(Connection connection, Authentication authentication, UUID institutionId,
                                       UUID examinationId, UUID studentId, MarkData mark, UUID previousResultId,
                                       String reason, TraceContext context) throws SQLException {
        String grade = grade(mark.mark(), mark.passMark(), mark.maxMark());
        BigDecimal sgpa = gradePoint(grade).setScale(2, RoundingMode.HALF_UP);
        int version = nextVersion(connection, institutionId, examinationId, studentId);
        UUID resultId = UUID.randomUUID();
        BigDecimal cgpa = computeCgpa(connection, institutionId, studentId, examinationId, sgpa);
        execute(connection, "insert into result_versions(result_id,institution_id,examination_id,student_id,mark,grade,sgpa,cgpa,version,state,previous_result_id,published_at) values (?,?,?,?,?,?,?,?,?,'PUBLISHED',?,now())",
                resultId, institutionId, examinationId, studentId, mark.mark(), grade, sgpa, cgpa, version,
                previousResultId);
        record(connection, authentication, institutionId, resultId,
                previousResultId == null ? "assessment.result.publish" : "assessment.result.correct",
                reason, previousResultId == null ? "RESULT_PUBLISHED" : "RESULT_CORRECTED", context);
        return new ResultView(resultId, institutionId, studentId, examinationId, mark.mark(), grade, sgpa, cgpa,
                version, "PUBLISHED");
    }

    private static int nextVersion(Connection connection, UUID institutionId, UUID examinationId, UUID studentId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select coalesce(max(version),0)+1 from result_versions where institution_id=? and examination_id=? and student_id=?")) {
            statement.setObject(1, institutionId);
            statement.setObject(2, examinationId);
            statement.setObject(3, studentId);
            try (ResultSet resultSet = statement.executeQuery()) {
                resultSet.next();
                return resultSet.getInt(1);
            }
        }
    }

    private static BigDecimal computeCgpa(Connection connection, UUID institutionId, UUID studentId,
                                          UUID examinationId, BigDecimal pendingSgpa) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select coalesce(avg(sgpa),0) from (select examination_id, sgpa from (select distinct on (examination_id) examination_id, sgpa from result_versions where institution_id=? and student_id=? and state='PUBLISHED' order by examination_id,version desc) latest where examination_id<>? union all select ?::uuid, ?::numeric) combined")) {
            statement.setObject(1, institutionId);
            statement.setObject(2, studentId);
            statement.setObject(3, examinationId);
            statement.setObject(4, examinationId);
            statement.setBigDecimal(5, pendingSgpa);
            try (ResultSet resultSet = statement.executeQuery()) {
                resultSet.next();
                return resultSet.getBigDecimal(1).setScale(2, RoundingMode.HALF_UP);
            }
        }
    }

    private static MarkData loadSchemeForResult(Connection connection, ResultView result) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select s.pass_mark,s.max_mark from examinations e join assessment_schemes s on s.scheme_id=e.scheme_id and s.institution_id=e.institution_id where e.examination_id=? and e.institution_id=?")) {
            statement.setObject(1, result.examinationId());
            statement.setObject(2, result.institutionId());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) throw new AssessmentException(AssessmentError.NOT_FOUND);
                return new MarkData(null, result.mark(), "APPROVED", resultSet.getBigDecimal(1), resultSet.getBigDecimal(2));
            }
        }
    }

    private static MarkData loadMarks(Connection connection, UUID institutionId, UUID examinationId, UUID studentId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select m.mark,m.state,s.pass_mark,s.max_mark from marks m join examinations e on e.examination_id=m.examination_id and e.institution_id=m.institution_id join assessment_schemes s on s.scheme_id=e.scheme_id and s.institution_id=e.institution_id where m.institution_id=? and m.examination_id=? and m.student_id=? order by m.created_at desc limit 1")) {
            statement.setObject(1, institutionId);
            statement.setObject(2, examinationId);
            statement.setObject(3, studentId);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? new MarkData(null, resultSet.getBigDecimal(1), resultSet.getString(2),
                        resultSet.getBigDecimal(3), resultSet.getBigDecimal(4)) : null;
            }
        }
    }

    private static BigDecimal weightedMark(Connection connection, UUID institutionId, UUID examinationId,
                                           BigDecimal overallMark, Map<String, BigDecimal> componentMarks)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select c.component_name,c.weight,s.max_mark from examinations e "
                        + "join assessment_schemes s on s.scheme_id=e.scheme_id and s.institution_id=e.institution_id "
                        + "join assessment_scheme_components c on c.scheme_id=s.scheme_id "
                        + "where e.examination_id=? and e.institution_id=? order by c.component_name")) {
            statement.setObject(1, examinationId);
            statement.setObject(2, institutionId);
            BigDecimal total = BigDecimal.ZERO;
            BigDecimal maxMark = null;
            int componentCount = 0;
            boolean overallOnly = false;
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    componentCount++;
                    String name = resultSet.getString(1);
                    BigDecimal weight = resultSet.getBigDecimal(2);
                    maxMark = resultSet.getBigDecimal(3);
                    overallOnly = "overall".equals(name);
                    if (overallOnly) {
                        if (componentMarks != null && !componentMarks.isEmpty()) {
                            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
                        }
                        return checkedMark(overallMark, maxMark);
                    }
                    if (componentMarks == null || !componentMarks.containsKey(name)) {
                        throw new AssessmentException(AssessmentError.INVALID_REQUEST);
                    }
                    total = total.add(checkedMark(componentMarks.get(name), maxMark)
                            .multiply(weight).divide(HUNDRED, 4, RoundingMode.HALF_UP));
                }
            }
            if (componentCount == 0 || overallOnly || componentMarks == null
                    || componentMarks.size() != componentCount) {
                throw new AssessmentException(AssessmentError.INVALID_REQUEST);
            }
            return total.setScale(2, RoundingMode.HALF_UP);
        }
    }

    private static BigDecimal checkedMark(BigDecimal mark, BigDecimal maxMark) {
        if (mark == null || maxMark == null || mark.signum() < 0 || mark.compareTo(maxMark) > 0) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
        return mark;
    }

    private static MarkState latestMark(Connection connection, UUID institutionId, UUID examinationId, UUID studentId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select mark_id,state from marks where institution_id=? and examination_id=? and student_id=? order by created_at desc limit 1")) {
            statement.setObject(1, institutionId);
            statement.setObject(2, examinationId);
            statement.setObject(3, studentId);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? new MarkState(resultSet.getObject(1, UUID.class), resultSet.getString(2)) : null;
            }
        }
    }

    private static UUID latestPublished(Connection connection, UUID institutionId, UUID studentId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select result_id from result_versions where institution_id=? and student_id=? and state='PUBLISHED' order by version desc,published_at desc limit 1")) {
            statement.setObject(1, institutionId);
            statement.setObject(2, studentId);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getObject(1, UUID.class) : null;
            }
        }
    }

    private static ResultView loadResult(Connection connection, UUID resultId, UUID institutionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select result_id,institution_id,student_id,examination_id,mark,grade,sgpa,cgpa,version,state from result_versions where result_id=? and institution_id=?")) {
            statement.setObject(1, resultId);
            statement.setObject(2, institutionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) throw new AssessmentException(AssessmentError.NOT_FOUND);
                return new ResultView(resultSet.getObject(1, UUID.class), resultSet.getObject(2, UUID.class),
                        resultSet.getObject(3, UUID.class), resultSet.getObject(4, UUID.class), resultSet.getBigDecimal(5),
                        resultSet.getString(6), resultSet.getBigDecimal(7), resultSet.getBigDecimal(8),
                        resultSet.getInt(9), resultSet.getString(10));
            }
        }
    }

    private static TranscriptView loadTranscript(Connection connection, UUID transcriptId, UUID institutionId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select transcript_id,institution_id,student_id,result_version_id,document_reference,expires_at from transcript_documents where transcript_id=? and institution_id=?")) {
            statement.setObject(1, transcriptId);
            statement.setObject(2, institutionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) throw new AssessmentException(AssessmentError.TRANSCRIPT_UNAVAILABLE);
                return new TranscriptView(resultSet.getObject(1, UUID.class), resultSet.getObject(2, UUID.class),
                        resultSet.getObject(3, UUID.class), resultSet.getObject(4, UUID.class), resultSet.getString(5),
                        resultSet.getTimestamp(6).toInstant());
            }
        }
    }

    private static TranscriptView existingTranscript(Connection connection, UUID institutionId, UUID studentId,
                                                    UUID resultVersionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select transcript_id,institution_id,student_id,result_version_id,document_reference,expires_at "
                        + "from transcript_documents where institution_id=? and student_id=? and result_version_id=? "
                        + "order by created_at desc, transcript_id desc limit 1")) {
            statement.setObject(1, institutionId);
            statement.setObject(2, studentId);
            statement.setObject(3, resultVersionId);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? new TranscriptView(result.getObject(1, UUID.class), result.getObject(2, UUID.class),
                        result.getObject(3, UUID.class), result.getObject(4, UUID.class), result.getString(5),
                        result.getTimestamp(6).toInstant()) : null;
            }
        }
    }

    private static void ensureScheme(Connection connection, UUID schemeId, UUID institutionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select 1 from assessment_schemes where scheme_id=? and institution_id=? and state='ACTIVE'")) {
            statement.setObject(1, schemeId);
            statement.setObject(2, institutionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) throw new AssessmentException(AssessmentError.NOT_FOUND);
            }
        }
    }

    private static void ensureExam(Connection connection, UUID examinationId, UUID institutionId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select 1 from examinations where examination_id=? and institution_id=? and state='OPEN'")) {
            statement.setObject(1, examinationId);
            statement.setObject(2, institutionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) throw new AssessmentException(AssessmentError.NOT_FOUND);
            }
        }
    }

    private static void record(Connection connection, Authentication authentication, UUID institutionId, UUID targetId,
                               String operation, String reason, String eventType) throws SQLException {
        record(connection, authentication, institutionId, targetId, operation, reason, eventType, null);
    }

    private static void record(Connection connection, Authentication authentication, UUID institutionId, UUID targetId,
                               String operation, String reason, String eventType, TraceContext context) throws SQLException {
        UUID eventId = UUID.randomUUID();
        execute(connection, "insert into assessment_audit(institution_id,target_id,operation,actor_subject,reason,correlation_id,traceparent,created_at) values (?,?,?,?,?,?,?,now())",
                institutionId, targetId, operation, authentication.getName(), reason.trim(),
                context == null ? null : context.correlationId(), context == null ? null : context.traceparent());
        execute(connection, "insert into assessment_outbox(event_id,institution_id,aggregate_id,event_type,payload,created_at,published) values (?,?,?,?,?::jsonb,now(),false)",
                eventId, institutionId, targetId, eventType(eventType), eventPayload(eventId, authentication,
                        institutionId, targetId, operation, eventType, context));
    }

    private static void recordTranscript(Connection connection, Authentication authentication, UUID institutionId,
                                         UUID transcriptId, UUID studentId, UUID resultVersionId, String reference,
                                         String operation, String reason, TraceContext context) throws SQLException {
        UUID eventId = UUID.randomUUID();
        execute(connection, "insert into assessment_audit(institution_id,target_id,operation,actor_subject,reason,correlation_id,traceparent,created_at) values (?,?,?,?,?,?,?,now())",
                institutionId, transcriptId, operation, authentication.getName(), reason.trim(),
                context == null ? null : context.correlationId(), context == null ? null : context.traceparent());
        String data = "\"studentId\":\"" + studentId + "\",\"resultVersionId\":\"" + resultVersionId
                + "\",\"documentReference\":\"" + json(reference) + "\"";
        execute(connection, "insert into assessment_outbox(event_id,institution_id,aggregate_id,event_type,payload,created_at,published) values (?,?,?,?,?::jsonb,now(),false)",
                eventId, institutionId, transcriptId, eventType("TRANSCRIPT_CREATED"), eventPayload(eventId,
                        authentication, institutionId, transcriptId, operation, "TRANSCRIPT_CREATED", context, data));
    }

    private static String eventType(String eventType) {
        return switch (eventType) {
            case "RESULT_PUBLISHED" -> "assessment.result.published";
            case "RESULT_CORRECTED" -> "assessment.result.corrected";
            case "TRANSCRIPT_CREATED" -> "assessment.transcript.generated";
            default -> "assessment." + eventType.toLowerCase(Locale.ROOT);
        };
    }

    private static String eventPayload(UUID eventId, Authentication authentication, UUID institutionId,
                                       UUID targetId, String operation, String eventType, TraceContext context) {
        return eventPayload(eventId, authentication, institutionId, targetId, operation, eventType, context, null);
    }

    private static String eventPayload(UUID eventId, Authentication authentication, UUID institutionId,
                                       UUID targetId, String operation, String eventType, TraceContext context,
                                       String extraData) {
        String actorId = intentHash(authentication.getName()).substring(0, 32);
        UUID correlationId = context == null ? UUID.randomUUID() : context.correlationId();
        UUID causationId = UUID.randomUUID();
        String subject = "assessment/" + targetId;
        return "{"
                + "\"specversion\":\"1.0\","
                + "\"id\":\"" + eventId + "\","
                + "\"type\":\"" + json(eventType(eventType)) + "\","
                + "\"source\":\"assessment-result-service\","
                + "\"time\":\"" + Instant.now() + "\","
                + "\"subject\":\"" + subject + "\","
                + "\"schemaVersion\":\"v1\","
                + "\"aggregateId\":\"" + targetId + "\","
                + "\"institutionId\":\"" + institutionId + "\","
                + "\"actorId\":\"" + actorId + "\","
                + "\"correlationId\":\"" + correlationId + "\","
                + (context == null ? "" : "\"traceparent\":\"" + context.traceparent() + "\",")
                + "\"causationId\":\"" + causationId + "\","
                + "\"datacontenttype\":\"application/json\","
                + "\"dataschema\":\"https://contracts.placementportal.local/json-schema/v1/event-envelope.schema.json\","
                + "\"privacy\":{\"purpose\":\"academic-delivery\",\"jurisdiction\":\"IN_DPDP\","
                + "\"legalBasis\":\"legitimate-interest\",\"noticeVersion\":\"v1\","
                + "\"retentionClass\":\"assessment-record\",\"institutionId\":\"" + institutionId + "\","
                + "\"installationRegion\":\"IN\",\"dataSubjectRef\":\"aggregate:" + targetId + "\"},"
                + "\"data\":{\"aggregateId\":\"" + targetId + "\",\"operation\":\"" + json(operation) + "\""
                + (extraData == null ? "" : "," + extraData) + "}"
                + "}";
    }

    private static TraceContext traceContext(String correlationId, String traceparent) {
        if (correlationId == null && traceparent == null) return null;
        if (correlationId == null || traceparent == null
                || !traceparent.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
        try {
            return new TraceContext(UUID.fromString(correlationId), traceparent);
        } catch (IllegalArgumentException exception) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
    }

    private static String json(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static UUID claim(Connection connection, String operation, UUID institutionId, String key, String intent)
            throws SQLException {
        UUID result = UUID.randomUUID();
        String hash = intentHash(intent);
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into assessment_idempotency(operation,institution_id,idempotency_key,intent_hash,result_id,created_at) values (?,?,?,?,?,now()) on conflict do nothing")) {
            statement.setString(1, operation);
            statement.setObject(2, institutionId);
            statement.setString(3, key);
            statement.setString(4, hash);
            statement.setObject(5, result);
            if (statement.executeUpdate() == 1) return null;
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "select intent_hash,result_id from assessment_idempotency where operation=? and institution_id=? and idempotency_key=?")) {
            statement.setString(1, operation);
            statement.setObject(2, institutionId);
            statement.setString(3, key);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) throw new AssessmentException(AssessmentError.DATABASE_UNAVAILABLE);
                if (!hash.equals(resultSet.getString(1))) throw new AssessmentException(AssessmentError.IDEMPOTENCY_CONFLICT);
                UUID prior = resultSet.getObject(2, UUID.class);
                if (prior == null) throw new AssessmentException(AssessmentError.DATABASE_UNAVAILABLE);
                return prior;
            }
        }
    }

    private static void complete(Connection connection, String operation, UUID institutionId, String key, UUID result)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "update assessment_idempotency set result_id=? where operation=? and institution_id=? and idempotency_key=?")) {
            statement.setObject(1, result);
            statement.setString(2, operation);
            statement.setObject(3, institutionId);
            statement.setString(4, key);
            if (statement.executeUpdate() != 1) throw new AssessmentException(AssessmentError.DATABASE_UNAVAILABLE);
        }
    }

    private static void execute(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < values.length; index++) statement.setObject(index + 1, values[index]);
            statement.executeUpdate();
        }
    }

    private static void rollback(Connection connection) throws SQLException {
        connection.rollback();
    }

    private static String intentHash(String intent) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(intent.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }

    private static boolean isWorkflowState(String state) {
        return "REVIEWED".equals(state) || "MODERATED".equals(state) || "APPROVED".equals(state);
    }

    private static boolean canAdvance(String current, String target) {
        return ("ENTERED".equals(current) && "REVIEWED".equals(target))
                || ("REVIEWED".equals(current) && "MODERATED".equals(target))
                || ("MODERATED".equals(current) && "APPROVED".equals(target));
    }

    private static void validateScheme(AssessmentSchemeCommand command) {
        if (command == null || command.institutionId() == null || command.name() == null
                || command.name().isBlank() || command.name().length() > 200 || command.passMark() == null
                || command.maxMark() == null || command.maxMark().signum() <= 0 || command.passMark().signum() < 0
                || command.passMark().compareTo(command.maxMark()) > 0) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
        normalizedComponents(command);
    }

    private static List<ComponentWeight> normalizedComponents(AssessmentSchemeCommand command) {
        if (command == null || command.components() == null || command.components().isEmpty()) {
            return List.of(new ComponentWeight("overall", BigDecimal.valueOf(100)));
        }
        BigDecimal total = BigDecimal.ZERO;
        Set<String> names = new HashSet<>();
        for (ComponentWeight component : command.components()) {
            if (component == null || component.name() == null || component.name().isBlank()
                    || component.name().length() > 100 || component.weight() == null
                    || component.weight().signum() <= 0) {
                throw new AssessmentException(AssessmentError.INVALID_REQUEST);
            }
            if (!names.add(component.name().trim())) {
                throw new AssessmentException(AssessmentError.INVALID_REQUEST);
            }
            total = total.add(component.weight());
        }
        if (total.compareTo(BigDecimal.valueOf(100)) != 0) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
        return command.components();
    }

    private static void validateExamination(ExaminationCommand command) {
        if (command == null || command.institutionId() == null || command.schemeId() == null
                || command.courseId() == null || command.termId() == null || command.startsAt() == null) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
    }

    private static void validateMark(MarkCommand command) {
        if (command == null || command.institutionId() == null || command.examinationId() == null
                || command.studentId() == null || command.mark() == null || command.mark().signum() < 0) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
    }

    private static void requireKey(String key) {
        if (key == null || key.length() < 8 || key.length() > 128) {
            throw new AssessmentException(AssessmentError.INVALID_REQUEST);
        }
    }

    private record MarkData(UUID markId, BigDecimal mark, String state, BigDecimal passMark, BigDecimal maxMark) {
    }

    private record MarkState(UUID markId, String state) {
    }

    private record TraceContext(UUID correlationId, String traceparent) {
    }
}
