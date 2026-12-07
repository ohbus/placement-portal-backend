package com.subhrodip.placementportal.assessment

import com.fasterxml.jackson.databind.ObjectMapper
import io.micrometer.core.instrument.Metrics
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton

import javax.sql.DataSource
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.sql.Connection
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Instant
import java.util.HexFormat
import java.util.Locale
import java.util.UUID

@Singleton
class AssessmentService(private val dataSource: DataSource?) {
    fun createScheme(authentication: Authentication?, command: AssessmentSchemeCommand?, idempotencyKey: String?): UUID {
        val command = validateScheme(command)
        AssessmentAuthorization.requireOperator(authentication, command.institutionId, command.reason)
        val idempotencyKey = requireKey(idempotencyKey)
        val schemeId = UUID.randomUUID()
        try {
            dataSource!!.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val prior = claim(connection, "assessment.scheme.create", command.institutionId,
                            idempotencyKey, schemeIntent(command))
                    if (prior != null) {
                        connection.commit()
                        return prior
                    }
                    execute(connection, "insert into assessment_schemes(scheme_id,institution_id,name,pass_mark,max_mark,state,created_at) values (?,?,?,?,?,'ACTIVE',now())",
                            schemeId, command.institutionId, command.name!!.trim(), command.passMark, command.maxMark)
                    for (component in normalizedComponents(command)) {
                        execute(connection, "insert into assessment_scheme_components(scheme_id,component_name,weight) values (?,?,?)",
                                schemeId, component.name!!.trim(), component.weight)
                    }
                    record(connection, authentication, command.institutionId!!, schemeId,
                            "assessment.scheme.create", command.reason, "SCHEME_CREATED")
                    complete(connection, "assessment.scheme.create", command.institutionId, idempotencyKey, schemeId)
                    connection.commit()
                    return schemeId
                } catch (exception: Exception) {
                    connection.rollback()
                    throw exception
                }
            }
        } catch (exception: SQLException) {
            throw AssessmentException(AssessmentError.DATABASE_UNAVAILABLE)
        }
    }

    fun createExamination(authentication: Authentication?, command: ExaminationCommand?, idempotencyKey: String?): UUID {
        val command = validateExamination(command)
        AssessmentAuthorization.requireOperator(authentication, command.institutionId, command.reason)
        val idempotencyKey = requireKey(idempotencyKey)
        val examinationId = UUID.randomUUID()
        try {
            dataSource!!.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val prior = claim(connection, "assessment.examination.create", command.institutionId,
                            idempotencyKey, examinationIntent(command))
                    if (prior != null) {
                        connection.commit()
                        return prior
                    }
                    ensureScheme(connection, command.schemeId, command.institutionId)
                    execute(connection, "insert into examinations(examination_id,institution_id,scheme_id,course_id,term_id,starts_at,state,created_at) values (?,?,?,?,?,?,'OPEN',now())",
                            examinationId, command.institutionId, command.schemeId, command.courseId,
                            command.termId, Timestamp.from(command.startsAt))
                    record(connection, authentication, command.institutionId!!, examinationId,
                            "assessment.examination.create", command.reason, "EXAMINATION_CREATED")
                    complete(connection, "assessment.examination.create", command.institutionId, idempotencyKey, examinationId)
                    connection.commit()
                    return examinationId
                } catch (exception: Exception) {
                    connection.rollback()
                    throw exception
                }
            }
        } catch (exception: SQLException) {
            throw AssessmentException(AssessmentError.DATABASE_UNAVAILABLE)
        }
    }

    fun recordMark(authentication: Authentication?, command: MarkCommand?, idempotencyKey: String?): UUID {
        val command = validateMark(command)
        AssessmentAuthorization.requireOperator(authentication, command.institutionId, command.reason)
        val idempotencyKey = requireKey(idempotencyKey)
        val markId = UUID.randomUUID()
        try {
            dataSource!!.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val prior = claim(connection, "assessment.mark.record", command.institutionId,
                            idempotencyKey, markIntent(command))
                    if (prior != null) {
                        connection.commit()
                        return prior
                    }
                    ensureExam(connection, command.examinationId, command.institutionId)
                    val weightedMark = weightedMark(connection, command.institutionId, command.examinationId,
                            command.mark, command.componentMarks)
                    execute(connection, "insert into marks(mark_id,institution_id,examination_id,student_id,mark,state,created_at) values (?,?,?,?,?,'ENTERED',now())",
                            markId, command.institutionId, command.examinationId, command.studentId, weightedMark)
                    record(connection, authentication, command.institutionId!!, markId,
                            "assessment.mark.record", command.reason, "MARK_ENTERED")
                    complete(connection, "assessment.mark.record", command.institutionId, idempotencyKey, markId)
                    connection.commit()
                    Metrics.counter("assessment.operations", "operation", "mark", "outcome", "entered").increment()
                    return markId
                } catch (exception: Exception) {
                    connection.rollback()
                    throw exception
                }
            }
        } catch (exception: SQLException) {
            throw AssessmentException(AssessmentError.DATABASE_UNAVAILABLE)
        }
    }

    fun advanceMark(authentication: Authentication?, institutionId: UUID?, examinationId: UUID?, studentId: UUID?, targetState: String?, idempotencyKey: String?, reason: String?): UUID {
        if (institutionId == null || examinationId == null || studentId == null || targetState == null ||
                !isWorkflowState(targetState)) {
            throw AssessmentException(AssessmentError.INVALID_REQUEST)
        }
        AssessmentAuthorization.requireWorkflowRole(authentication, institutionId, reason, targetState)
        val idempotencyKey = requireKey(idempotencyKey)
        try {
            dataSource!!.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val operation = "assessment.mark." + targetState.lowercase(Locale.ROOT)
                    val prior = claim(connection, operation, institutionId, idempotencyKey,
                            "$examinationId:$studentId:$targetState")
                    if (prior != null) {
                        connection.commit()
                        return prior
                    }
                    val current = latestMark(connection, institutionId, examinationId, studentId)
                    if (current == null || !canAdvance(current.state, targetState)) {
                        throw AssessmentException(AssessmentError.PUBLICATION_BLOCKED)
                    }
                    val updated = execute(
                        connection,
                        "update marks set state=? where mark_id=? and institution_id=? and state=?",
                        targetState, current.markId, institutionId, current.state
                    )
                    if (updated != 1) {
                        throw AssessmentException(AssessmentError.PUBLICATION_BLOCKED)
                    }
                    record(connection, authentication, institutionId, current.markId, operation, reason,
                            "MARK_" + targetState)
                    complete(connection, operation, institutionId, idempotencyKey, current.markId)
                    connection.commit()
                    Metrics.counter("assessment.operations", "operation", "mark_" + targetState.lowercase(Locale.ROOT),
                            "outcome", "advanced").increment()
                    return current.markId
                } catch (exception: Exception) {
                    connection.rollback()
                    throw exception
                }
            }
        } catch (exception: SQLException) {
            throw AssessmentException(AssessmentError.DATABASE_UNAVAILABLE)
        }
    }

    fun publish(
        authentication: Authentication?,
        institutionId: UUID?,
        examinationId: UUID?,
        studentId: UUID?,
        idempotencyKey: String?,
        reason: String?,
        correlationId: String? = null,
        traceparent: String? = null,
    ): ResultView {
        if (institutionId == null || examinationId == null || studentId == null) {
            throw AssessmentException(AssessmentError.INVALID_REQUEST)
        }
        val context = traceContext(correlationId, traceparent)
        AssessmentAuthorization.requireOperator(authentication, institutionId, reason)
        AssessmentAuthorization.requireMfa(authentication)
        val idempotencyKey = requireKey(idempotencyKey)
        try {
            dataSource!!.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val prior = claim(connection, "assessment.result.publish", institutionId,
                            idempotencyKey, "$examinationId:$studentId")
                    if (prior != null) {
                        val result = loadResult(connection, prior, institutionId)
                        connection.commit()
                        return result
                    }
                    val mark = loadMarks(connection, institutionId, examinationId, studentId)
                    if (mark == null || !"APPROVED".equals(mark.state) ||
                        hasPublishedResult(connection, institutionId, examinationId, studentId)
                    ) {
                        throw AssessmentException(AssessmentError.PUBLICATION_BLOCKED)
                    }
                    val result = insertPublished(connection, authentication, institutionId, examinationId,
                            studentId, mark, null, reason, context)
                    complete(connection, "assessment.result.publish", institutionId, idempotencyKey, result.resultId)
                    connection.commit()
                    Metrics.counter("assessment.operations", "operation", "result_publish", "outcome", "published").increment()
                    return result
                } catch (exception: Exception) {
                    connection.rollback()
                    throw exception
                }
            }
        } catch (exception: SQLException) {
            throw AssessmentException(AssessmentError.DATABASE_UNAVAILABLE)
        }
    }

    fun correctPublished(
        authentication: Authentication?,
        institutionId: UUID?,
        resultId: UUID?,
        correctedMark: BigDecimal?,
        idempotencyKey: String?,
        reason: String?,
        correlationId: String? = null,
        traceparent: String? = null,
    ): ResultView {
        if (institutionId == null || resultId == null || correctedMark == null) {
            throw AssessmentException(AssessmentError.INVALID_REQUEST)
        }
        val context = traceContext(correlationId, traceparent)
        AssessmentAuthorization.requireAuthority(authentication, institutionId, reason)
        AssessmentAuthorization.requireMfa(authentication)
        val idempotencyKey = requireKey(idempotencyKey)
        try {
            dataSource!!.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val prior = claim(connection, "assessment.result.correct", institutionId, idempotencyKey,
                            "$resultId:${normalizeDecimal(correctedMark)}")
                    if (prior != null) {
                        val result = loadResult(connection, prior, institutionId)
                        connection.commit()
                        return result
                    }
                    val previous = loadResult(connection, resultId, institutionId)
                    if (!"PUBLISHED".equals(previous.state)) {
                        throw AssessmentException(AssessmentError.PUBLICATION_BLOCKED)
                    }
                    val scheme = loadSchemeForResult(connection, previous)
                    if (correctedMark.signum() < 0 || correctedMark.compareTo(scheme.maxMark) > 0) {
                        throw AssessmentException(AssessmentError.INVALID_REQUEST)
                    }
                    val result = insertPublished(connection, authentication, institutionId,
                            previous.examinationId, previous.studentId,
                            MarkData(null, correctedMark, "APPROVED", scheme.passMark, scheme.maxMark),
                            previous.resultId, reason, context)
                    complete(connection, "assessment.result.correct", institutionId, idempotencyKey, result.resultId)
                    connection.commit()
                    Metrics.counter("assessment.operations", "operation", "result_correct", "outcome", "corrected").increment()
                    return result
                } catch (exception: Exception) {
                    connection.rollback()
                    throw exception
                }
            }
        } catch (exception: SQLException) {
            throw AssessmentException(AssessmentError.DATABASE_UNAVAILABLE)
        }
    }

    fun generateTranscript(
        authentication: Authentication?,
        institutionId: UUID?,
        studentId: UUID?,
        idempotencyKey: String?,
        reason: String?,
        correlationId: String? = null,
        traceparent: String? = null,
    ): TranscriptView {
        if (institutionId == null || studentId == null) {
            throw AssessmentException(AssessmentError.INVALID_REQUEST)
        }
        val context = traceContext(correlationId, traceparent)
        AssessmentAuthorization.requireOperator(authentication, institutionId, reason)
        val idempotencyKey = requireKey(idempotencyKey)
        try {
            dataSource!!.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val prior = claim(connection, "assessment.transcript.generate", institutionId,
                            idempotencyKey, studentId.toString())
                    if (prior != null) {
                        val view = loadTranscript(connection, prior, institutionId)
                        connection.commit()
                        return view
                    }
                    val resultVersionId = latestPublished(connection, institutionId, studentId)
                    if (resultVersionId == null) {
                        throw AssessmentException(AssessmentError.TRANSCRIPT_UNAVAILABLE)
                    }
                    val existing = existingTranscript(connection, institutionId, studentId, resultVersionId)
                    if (existing != null) {
                        complete(connection, "assessment.transcript.generate", institutionId, idempotencyKey, existing.transcriptId)
                        connection.commit()
                        return existing
                    }
                    val transcriptId = UUID.randomUUID()
                    val expiresAt = Instant.now().plusSeconds(300)
                    val reference = "private://transcripts/" + transcriptId
                    val transcriptInsert = connection.setSavepoint()
                    try {
                        execute(connection, "insert into transcript_documents(transcript_id,institution_id,student_id,result_version_id,document_reference,expires_at,created_at) values (?,?,?,?,?,?,now())",
                                transcriptId, institutionId, studentId, resultVersionId, reference, Timestamp.from(expiresAt))
                    } catch (exception: SQLException) {
                        if (!"23505".equals(exception.sqlState)) throw exception
                        connection.rollback(transcriptInsert)
                        val concurrent = existingTranscript(connection, institutionId, studentId, resultVersionId)
                        if (concurrent == null) throw exception
                        complete(connection, "assessment.transcript.generate", institutionId, idempotencyKey,
                                concurrent.transcriptId)
                        connection.commit()
                        return concurrent
                    }
                    recordTranscript(connection, authentication, institutionId, transcriptId, studentId, resultVersionId,
                            reference, "assessment.transcript.generate", reason, context)
                    complete(connection, "assessment.transcript.generate", institutionId, idempotencyKey, transcriptId)
                    connection.commit()
                    Metrics.counter("assessment.operations", "operation", "transcript_generate", "outcome", "created").increment()
                    return TranscriptView(transcriptId, institutionId, studentId, resultVersionId, reference, expiresAt)
                } catch (exception: Exception) {
                    connection.rollback()
                    throw exception
                }
            }
        } catch (exception: SQLException) {
            throw AssessmentException(AssessmentError.DATABASE_UNAVAILABLE)
        }
    }

    fun getTranscript(authentication: Authentication?, institutionId: UUID?, transcriptId: UUID?, reason: String?): TranscriptView {
        if (institutionId == null || transcriptId == null) {
            throw AssessmentException(AssessmentError.INVALID_REQUEST)
        }
        AssessmentAuthorization.requireOperator(authentication, institutionId, reason)
        try {
            dataSource!!.connection.use { connection ->
                val transcript = loadTranscript(connection, transcriptId, institutionId)
                if (!transcript.expiresAt.isAfter(Instant.now())) {
                    throw AssessmentException(AssessmentError.TRANSCRIPT_UNAVAILABLE)
                }
                Metrics.counter("assessment.operations", "operation", "transcript_get", "outcome", "served").increment()
                return transcript
            }
        } catch (exception: SQLException) {
            throw AssessmentException(AssessmentError.DATABASE_UNAVAILABLE)
        }
    }

    fun getResult(authentication: Authentication?, institutionId: UUID?, resultId: UUID?, reason: String?): ResultView {
        if (institutionId == null || resultId == null) {
            throw AssessmentException(AssessmentError.INVALID_REQUEST)
        }
        AssessmentAuthorization.requireOperator(authentication, institutionId, reason)
        try {
            dataSource!!.connection.use { connection ->
                return loadResult(connection, resultId, institutionId)
            }
        } catch (exception: SQLException) {
            throw AssessmentException(AssessmentError.DATABASE_UNAVAILABLE)
        }
    }

    private fun insertPublished(connection: Connection, authentication: Authentication?, institutionId: UUID, examinationId: UUID, studentId: UUID, mark: MarkData, previousResultId: UUID?, reason: String?, context: TraceContext?): ResultView {
        val grade = grade(mark.mark, mark.passMark, mark.maxMark)
        val sgpa = gradePoint(grade).setScale(2, RoundingMode.HALF_UP)
        val version = nextVersion(connection, institutionId, examinationId, studentId)
        val resultId = UUID.randomUUID()
        val cgpa = computeCgpa(connection, institutionId, studentId, examinationId, sgpa)
        execute(connection, "insert into result_versions(result_id,institution_id,examination_id,student_id,mark,grade,sgpa,cgpa,version,state,previous_result_id,published_at) values (?,?,?,?,?,?,?,?,?,'PUBLISHED',?,now())",
                resultId, institutionId, examinationId, studentId, mark.mark, grade, sgpa, cgpa, version,
                previousResultId)
        record(connection, authentication, institutionId, resultId,
                if (previousResultId == null) "assessment.result.publish" else "assessment.result.correct",
                reason, if (previousResultId == null) "RESULT_PUBLISHED" else "RESULT_CORRECTED", context)
        return ResultView(resultId, institutionId, studentId, examinationId, mark.mark, grade, sgpa, cgpa,
                version, "PUBLISHED")
    }

    companion object {
        private val HUNDRED = BigDecimal.valueOf(100)
        private val TRACEPARENT = Regex("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")
        private val OBJECT_MAPPER = ObjectMapper()
        @JvmStatic
        fun grade(mark: BigDecimal?, passMark: BigDecimal?, maxMark: BigDecimal?): String {
            if (mark == null || passMark == null || maxMark == null || maxMark.signum() <= 0 ||
                    mark.signum() < 0 || mark.compareTo(maxMark) > 0 || passMark.signum() < 0 ||
                    passMark.compareTo(maxMark) > 0) {
                throw AssessmentException(AssessmentError.INVALID_REQUEST)
            }
            val percentage = mark.multiply(HUNDRED).divide(maxMark, 4, RoundingMode.HALF_UP)
            val passPercentage = passMark.multiply(HUNDRED).divide(maxMark, 4, RoundingMode.HALF_UP)
            if (percentage.compareTo(passPercentage) < 0) return "F"
            if (percentage.compareTo(BigDecimal.valueOf(90)) >= 0) return "A"
            if (percentage.compareTo(BigDecimal.valueOf(80)) >= 0) return "B"
            if (percentage.compareTo(BigDecimal.valueOf(70)) >= 0) return "C"
            if (percentage.compareTo(BigDecimal.valueOf(60)) >= 0) return "D"
            return "E"
        }

        @JvmStatic
        fun gradePoint(grade: String?): BigDecimal {
            if (grade == null) throw AssessmentException(AssessmentError.INVALID_REQUEST)
            return when (grade) {
                "A" -> BigDecimal.TEN
                "B" -> BigDecimal.valueOf(8)
                "C" -> BigDecimal.valueOf(7)
                "D" -> BigDecimal.valueOf(6)
                "E" -> BigDecimal.valueOf(5)
                "F" -> BigDecimal.ZERO
                else -> throw AssessmentException(AssessmentError.INVALID_REQUEST)
            }
        }

        private fun hasPublishedResult(connection: Connection, institutionId: UUID, examinationId: UUID, studentId: UUID): Boolean {
            connection.prepareStatement(
                "select 1 from result_versions where institution_id=? and examination_id=? and student_id=? and state='PUBLISHED' limit 1 for update"
            ).use { statement ->
                statement.setObject(1, institutionId)
                statement.setObject(2, examinationId)
                statement.setObject(3, studentId)
                statement.executeQuery().use { resultSet ->
                    return resultSet.next()
                }
            }
        }

        private fun nextVersion(connection: Connection, institutionId: UUID, examinationId: UUID, studentId: UUID): Int {
            connection.prepareStatement(
                    "select version from result_versions where institution_id=? and examination_id=? and student_id=? order by version desc for update").use { statement ->
                statement.setObject(1, institutionId)
                statement.setObject(2, examinationId)
                statement.setObject(3, studentId)
                statement.executeQuery().use { resultSet ->
                    return if (resultSet.next()) resultSet.getInt(1) + 1 else 1
                }
            }
        }

        private fun computeCgpa(connection: Connection, institutionId: UUID, studentId: UUID, examinationId: UUID, pendingSgpa: BigDecimal): BigDecimal {
            connection.prepareStatement(
                    "select coalesce(avg(sgpa),0) from (select examination_id, sgpa from (select distinct on (examination_id) examination_id, sgpa from result_versions where institution_id=? and student_id=? and state='PUBLISHED' order by examination_id,version desc) latest where examination_id<>? union all select ?::uuid, ?::numeric) combined").use { statement ->
                statement.setObject(1, institutionId)
                statement.setObject(2, studentId)
                statement.setObject(3, examinationId)
                statement.setObject(4, examinationId)
                statement.setBigDecimal(5, pendingSgpa)
                statement.executeQuery().use { resultSet ->
                    resultSet.next()
                    return resultSet.getBigDecimal(1).setScale(2, RoundingMode.HALF_UP)
                }
            }
        }

        private fun loadSchemeForResult(connection: Connection, result: ResultView): MarkData {
            connection.prepareStatement(
                    "select s.pass_mark,s.max_mark from examinations e join assessment_schemes s on s.scheme_id=e.scheme_id and s.institution_id=e.institution_id where e.examination_id=? and e.institution_id=? for update of e").use { statement ->
                statement.setObject(1, result.examinationId)
                statement.setObject(2, result.institutionId)
                statement.executeQuery().use { resultSet ->
                    if (!resultSet.next()) throw AssessmentException(AssessmentError.NOT_FOUND)
                    return MarkData(null, result.mark, "APPROVED", resultSet.getBigDecimal(1), resultSet.getBigDecimal(2))
                }
            }
        }

        private fun loadMarks(connection: Connection, institutionId: UUID, examinationId: UUID, studentId: UUID): MarkData? {
            connection.prepareStatement(
                    "select m.mark,m.state,s.pass_mark,s.max_mark from marks m join examinations e on e.examination_id=m.examination_id and e.institution_id=m.institution_id join assessment_schemes s on s.scheme_id=e.scheme_id and s.institution_id=e.institution_id where m.institution_id=? and m.examination_id=? and m.student_id=? order by m.created_at desc, m.mark_id desc limit 1 for update of m, e").use { statement ->
                statement.setObject(1, institutionId)
                statement.setObject(2, examinationId)
                statement.setObject(3, studentId)
                statement.executeQuery().use { resultSet ->
                    return if (resultSet.next()) MarkData(null, resultSet.getBigDecimal(1), resultSet.getString(2),
                            resultSet.getBigDecimal(3), resultSet.getBigDecimal(4)) else null
                }
            }
        }

        private fun weightedMark(connection: Connection, institutionId: UUID?, examinationId: UUID?, overallMark: BigDecimal?, componentMarks: Map<String, BigDecimal>?): BigDecimal {
            connection.prepareStatement(
                    "select c.component_name,c.weight,s.max_mark from examinations e " +
                            "join assessment_schemes s on s.scheme_id=e.scheme_id and s.institution_id=e.institution_id " +
                            "join assessment_scheme_components c on c.scheme_id=s.scheme_id " +
                            "where e.examination_id=? and e.institution_id=? order by c.component_name").use { statement ->
                statement.setObject(1, examinationId)
                statement.setObject(2, institutionId)
                var total = BigDecimal.ZERO
                var maxMark: BigDecimal? = null
                var componentCount = 0
                var overallOnly = false
                statement.executeQuery().use { resultSet ->
                    while (resultSet.next()) {
                        componentCount++
                        val name = resultSet.getString(1)
                        val weight = resultSet.getBigDecimal(2)
                        maxMark = resultSet.getBigDecimal(3)
                        overallOnly = "overall".equals(name)
                        if (overallOnly) {
                            if (componentMarks != null && !componentMarks.isEmpty()) {
                                throw AssessmentException(AssessmentError.INVALID_REQUEST)
                            }
                            return checkedMark(overallMark, maxMark)
                        }
                        if (componentMarks == null || !componentMarks.containsKey(name)) {
                            throw AssessmentException(AssessmentError.INVALID_REQUEST)
                        }
                        total = total.add(checkedMark(componentMarks.get(name), maxMark)
                                .multiply(weight).divide(HUNDRED, 4, RoundingMode.HALF_UP))
                    }
                }
                if (componentCount == 0 || overallOnly || componentMarks == null ||
                        componentMarks.size != componentCount) {
                    throw AssessmentException(AssessmentError.INVALID_REQUEST)
                }
                return total.setScale(2, RoundingMode.HALF_UP)
            }
        }

        @JvmStatic
        private fun checkedMark(mark: BigDecimal?, maxMark: BigDecimal?): BigDecimal {
            if (mark == null || maxMark == null || mark.signum() < 0 || mark.compareTo(maxMark) > 0) {
                throw AssessmentException(AssessmentError.INVALID_REQUEST)
            }
            return mark
        }

        private fun latestMark(connection: Connection, institutionId: UUID, examinationId: UUID, studentId: UUID): MarkState? {
            connection.prepareStatement(
                    "select mark_id,state from marks where institution_id=? and examination_id=? and student_id=? order by created_at desc, mark_id desc limit 1 for update").use { statement ->
                statement.setObject(1, institutionId)
                statement.setObject(2, examinationId)
                statement.setObject(3, studentId)
                statement.executeQuery().use { resultSet ->
                    return if (resultSet.next()) MarkState(resultSet.getObject(1, UUID::class.java), resultSet.getString(2)) else null
                }
            }
        }

        private fun latestPublished(connection: Connection, institutionId: UUID, studentId: UUID): UUID? {
            connection.prepareStatement(
                    "select result_id from result_versions where institution_id=? and student_id=? and state='PUBLISHED' order by version desc,published_at desc limit 1").use { statement ->
                statement.setObject(1, institutionId)
                statement.setObject(2, studentId)
                statement.executeQuery().use { resultSet ->
                    return if (resultSet.next()) resultSet.getObject(1, UUID::class.java) else null
                }
            }
        }

        private fun loadResult(connection: Connection, resultId: UUID, institutionId: UUID): ResultView {
            connection.prepareStatement(
                    "select result_id,institution_id,student_id,examination_id,mark,grade,sgpa,cgpa,version,state from result_versions where result_id=? and institution_id=?").use { statement ->
                statement.setObject(1, resultId)
                statement.setObject(2, institutionId)
                statement.executeQuery().use { resultSet ->
                    if (!resultSet.next()) throw AssessmentException(AssessmentError.NOT_FOUND)
                    return ResultView(resultSet.getObject(1, UUID::class.java), resultSet.getObject(2, UUID::class.java),
                            resultSet.getObject(3, UUID::class.java), resultSet.getObject(4, UUID::class.java), resultSet.getBigDecimal(5),
                            resultSet.getString(6), resultSet.getBigDecimal(7), resultSet.getBigDecimal(8),
                            resultSet.getInt(9), resultSet.getString(10))
                }
            }
        }

        private fun loadTranscript(connection: Connection, transcriptId: UUID, institutionId: UUID): TranscriptView {
            connection.prepareStatement(
                    "select transcript_id,institution_id,student_id,result_version_id,document_reference,expires_at from transcript_documents where transcript_id=? and institution_id=?").use { statement ->
                statement.setObject(1, transcriptId)
                statement.setObject(2, institutionId)
                statement.executeQuery().use { resultSet ->
                    if (!resultSet.next()) throw AssessmentException(AssessmentError.TRANSCRIPT_UNAVAILABLE)
                    return TranscriptView(resultSet.getObject(1, UUID::class.java), resultSet.getObject(2, UUID::class.java),
                            resultSet.getObject(3, UUID::class.java), resultSet.getObject(4, UUID::class.java), resultSet.getString(5),
                            resultSet.getTimestamp(6).toInstant())
                }
            }
        }

        private fun existingTranscript(connection: Connection, institutionId: UUID, studentId: UUID, resultVersionId: UUID): TranscriptView? {
            connection.prepareStatement(
                    "select transcript_id,institution_id,student_id,result_version_id,document_reference,expires_at " +
                            "from transcript_documents where institution_id=? and student_id=? and result_version_id=? and expires_at > now() " +
                            "order by created_at desc, transcript_id desc limit 1").use { statement ->
                statement.setObject(1, institutionId)
                statement.setObject(2, studentId)
                statement.setObject(3, resultVersionId)
                statement.executeQuery().use { result ->
                    return if (result.next()) TranscriptView(result.getObject(1, UUID::class.java), result.getObject(2, UUID::class.java),
                            result.getObject(3, UUID::class.java), result.getObject(4, UUID::class.java), result.getString(5),
                            result.getTimestamp(6).toInstant()) else null
                }
            }
        }

        private fun ensureScheme(connection: Connection, schemeId: UUID?, institutionId: UUID?) {
            connection.prepareStatement(
                    "select 1 from assessment_schemes where scheme_id=? and institution_id=? and state='ACTIVE'").use { statement ->
                statement.setObject(1, schemeId)
                statement.setObject(2, institutionId)
                statement.executeQuery().use { resultSet ->
                    if (!resultSet.next()) throw AssessmentException(AssessmentError.NOT_FOUND)
                }
            }
        }

        private fun ensureExam(connection: Connection, examinationId: UUID?, institutionId: UUID?) {
            connection.prepareStatement(
                    "select 1 from examinations where examination_id=? and institution_id=? and state='OPEN'").use { statement ->
                statement.setObject(1, examinationId)
                statement.setObject(2, institutionId)
                statement.executeQuery().use { resultSet ->
                    if (!resultSet.next()) throw AssessmentException(AssessmentError.NOT_FOUND)
                }
            }
        }

        private fun record(connection: Connection, authentication: Authentication?, institutionId: UUID, targetId: UUID, operation: String, reason: String?, eventType: String, context: TraceContext? = null) {
            execute(connection, "insert into assessment_audit(institution_id,target_id,operation,actor_subject,reason,correlation_id,traceparent,created_at) values (?,?,?,?,?,?,?,now())",
                    institutionId, targetId, operation, authentication!!.name, reason!!.trim(),
                    context?.correlationId, context?.traceparent)
            if (eventType == "RESULT_PUBLISHED" || eventType == "RESULT_CORRECTED") {
                val eventId = UUID.randomUUID()
                execute(connection, "insert into assessment_outbox(event_id,institution_id,aggregate_id,event_type,payload,created_at,published) values (?,?,?,?,?::jsonb,now(),false)",
                        eventId, institutionId, targetId, eventType(eventType), eventPayload(eventId, authentication,
                                institutionId, targetId, operation, eventType, context))
            }
        }

        private fun recordTranscript(connection: Connection, authentication: Authentication?, institutionId: UUID, transcriptId: UUID, studentId: UUID, resultVersionId: UUID, reference: String, operation: String, reason: String?, context: TraceContext?) {
            val eventId = UUID.randomUUID()
            execute(connection, "insert into assessment_audit(institution_id,target_id,operation,actor_subject,reason,correlation_id,traceparent,created_at) values (?,?,?,?,?,?,?,now())",
                    institutionId, transcriptId, operation, authentication!!.name, reason!!.trim(),
                    context?.correlationId, context?.traceparent)
            val data = mapOf(
                "studentId" to studentId.toString(),
                "resultVersionId" to resultVersionId.toString(),
                "documentReference" to reference,
            )
            execute(connection, "insert into assessment_outbox(event_id,institution_id,aggregate_id,event_type,payload,created_at,published) values (?,?,?,?,?::jsonb,now(),false)",
                    eventId, institutionId, transcriptId, eventType("TRANSCRIPT_CREATED"), eventPayload(eventId,
                            authentication, institutionId, transcriptId, operation, "TRANSCRIPT_CREATED", context, data))
        }

        private fun eventType(eventType: String): String {
            return when (eventType) {
                "RESULT_PUBLISHED" -> "assessment.result.published"
                "RESULT_CORRECTED" -> "assessment.result.corrected"
                "TRANSCRIPT_CREATED" -> "assessment.transcript.generated"
                else -> "assessment." + eventType.lowercase(Locale.ROOT)
            }
        }

        private fun eventPayload(eventId: UUID, authentication: Authentication?, institutionId: UUID, targetId: UUID, operation: String, eventType: String, context: TraceContext?, extraData: Map<String, Any>? = null): String {
            val actorId = intentHash(authentication!!.name).substring(0, 32)
            val correlationId = (context?.correlationId ?: UUID.randomUUID()).toString()
            val causationId = UUID.randomUUID().toString()
            val subject = "assessment/$targetId"
            val data = linkedMapOf<String, Any>(
                "aggregateId" to targetId.toString(),
                "operation" to operation,
            )
            if (extraData != null) {
                data.putAll(extraData)
            }
            val envelope = linkedMapOf<String, Any>(
                "specversion" to "1.0",
                "id" to eventId.toString(),
                "type" to eventType(eventType),
                "source" to "assessment-result-service",
                "time" to Instant.now().toString(),
                "subject" to subject,
                "schemaVersion" to "v1",
                "aggregateId" to targetId.toString(),
                "institutionId" to institutionId.toString(),
                "actorId" to actorId,
                "correlationId" to correlationId,
            )
            if (context != null) {
                envelope["traceparent"] = context.traceparent
            }
            envelope["causationId"] = causationId
            envelope["datacontenttype"] = "application/json"
            envelope["dataschema"] = "https://contracts.placementportal.local/json-schema/v1/event-envelope.schema.json"
            envelope["privacy"] = linkedMapOf(
                "purpose" to "academic-delivery",
                "jurisdiction" to "IN_DPDP",
                "legalBasis" to "legitimate-interest",
                "noticeVersion" to "v1",
                "retentionClass" to "assessment-record",
                "institutionId" to institutionId.toString(),
                "installationRegion" to "IN",
                "dataSubjectRef" to "aggregate:$targetId",
            )
            envelope["data"] = data
            return OBJECT_MAPPER.writeValueAsString(envelope)
        }

        private fun traceContext(correlationId: String?, traceparent: String?): TraceContext? {
            if (correlationId == null && traceparent == null) return null
            if (correlationId == null || traceparent == null ||
                    !TRACEPARENT.matches(traceparent)) {
                throw AssessmentException(AssessmentError.INVALID_REQUEST)
            }
            try {
                return TraceContext(UUID.fromString(correlationId), traceparent)
            } catch (exception: IllegalArgumentException) {
                throw AssessmentException(AssessmentError.INVALID_REQUEST)
            }
        }

        private fun normalizeDecimal(value: BigDecimal): String =
            if (value.signum() == 0) "0" else value.stripTrailingZeros().toPlainString()

        private fun schemeIntent(command: AssessmentSchemeCommand): String {
            val components = normalizedComponents(command)
                .sortedBy { it.name!!.trim() }
                .joinToString(",") { "${it.name!!.trim()}=${normalizeDecimal(it.weight!!)}" }
            return "${command.institutionId}|${command.name!!.trim()}|${normalizeDecimal(command.passMark!!)}|${normalizeDecimal(command.maxMark!!)}|${command.reason!!.trim()}|$components"
        }

        private fun examinationIntent(command: ExaminationCommand): String =
            "${command.institutionId}|${command.schemeId}|${command.courseId}|${command.termId}|${command.startsAt}|${command.reason!!.trim()}"

        private fun markIntent(command: MarkCommand): String {
            val components = command.componentMarks.orEmpty().entries
                .sortedBy { it.key }
                .joinToString(",") { "${it.key}=${normalizeDecimal(it.value)}" }
            return "${command.institutionId}|${command.examinationId}|${command.studentId}|${normalizeDecimal(command.mark!!)}|${command.reason!!.trim()}|$components"
        }

        private fun claim(connection: Connection, operation: String, institutionId: UUID?, key: String?, intent: String): UUID? {
            val result = UUID.randomUUID()
            val hash = intentHash(intent)
            connection.prepareStatement(
                    "insert into assessment_idempotency(operation,institution_id,idempotency_key,intent_hash,result_id,created_at) values (?,?,?,?,?,now()) on conflict do nothing").use { statement ->
                statement.setString(1, operation)
                statement.setObject(2, institutionId)
                statement.setString(3, key)
                statement.setString(4, hash)
                statement.setObject(5, result)
                if (statement.executeUpdate() == 1) return null
            }
            connection.prepareStatement(
                    "select intent_hash,result_id from assessment_idempotency where operation=? and institution_id=? and idempotency_key=?").use { statement ->
                statement.setString(1, operation)
                statement.setObject(2, institutionId)
                statement.setString(3, key)
                statement.executeQuery().use { resultSet ->
                    if (!resultSet.next()) throw AssessmentException(AssessmentError.DATABASE_UNAVAILABLE)
                    if (!hash.equals(resultSet.getString(1))) throw AssessmentException(AssessmentError.IDEMPOTENCY_CONFLICT)
                    val prior = resultSet.getObject(2, UUID::class.java)
                    if (prior == null) throw AssessmentException(AssessmentError.DATABASE_UNAVAILABLE)
                    return prior
                }
            }
        }

        private fun complete(connection: Connection, operation: String, institutionId: UUID?, key: String?, result: UUID) {
            connection.prepareStatement(
                    "update assessment_idempotency set result_id=? where operation=? and institution_id=? and idempotency_key=?").use { statement ->
                statement.setObject(1, result)
                statement.setString(2, operation)
                statement.setObject(3, institutionId)
                statement.setString(4, key)
                if (statement.executeUpdate() != 1) throw AssessmentException(AssessmentError.DATABASE_UNAVAILABLE)
            }
        }

        private fun execute(connection: Connection, sql: String, vararg values: Any?): Int {
            connection.prepareStatement(sql).use { statement ->
                values.forEachIndexed { index, value -> statement.setObject(index + 1, value) }
                return statement.executeUpdate()
            }
        }


        private fun intentHash(intent: String): String {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(intent.toByteArray(StandardCharsets.UTF_8)))
            } catch (exception: NoSuchAlgorithmException) {
                throw IllegalStateException("SHA-256 unavailable", exception)
            }
        }

        @JvmStatic
        private fun isWorkflowState(state: String): Boolean {
            return "REVIEWED".equals(state) || "MODERATED".equals(state) || "APPROVED".equals(state)
        }

        @JvmStatic
        private fun canAdvance(current: String, target: String): Boolean {
            return ("ENTERED".equals(current) && "REVIEWED".equals(target)) ||
                    ("REVIEWED".equals(current) && "MODERATED".equals(target)) ||
                    ("MODERATED".equals(current) && "APPROVED".equals(target))
        }

        @JvmStatic
        private fun validateScheme(command: AssessmentSchemeCommand?): AssessmentSchemeCommand {
            if (command == null || command.institutionId == null || command.name == null ||
                    command.name.isBlank() || command.name.length > 200 || command.passMark == null ||
                    command.maxMark == null || command.maxMark.signum() <= 0 || command.passMark.signum() < 0 ||
                    command.passMark.compareTo(command.maxMark) > 0) {
                throw AssessmentException(AssessmentError.INVALID_REQUEST)
            }
            normalizedComponents(command)
            return command
        }

        @JvmStatic
        private fun normalizedComponents(command: AssessmentSchemeCommand?): List<ComponentWeight> {
            if (command == null || command.components == null || command.components.isEmpty()) {
                return listOf(ComponentWeight("overall", BigDecimal.valueOf(100)))
            }
            var total = BigDecimal.ZERO
            val names = mutableSetOf<String>()
            for (component in command.components) {
                if (component == null || component.name == null || component.name.isBlank() ||
                        component.name.length > 100 || component.weight == null ||
                        component.weight.signum() <= 0) {
                    throw AssessmentException(AssessmentError.INVALID_REQUEST)
                }
                if (!names.add(component.name.trim())) {
                    throw AssessmentException(AssessmentError.INVALID_REQUEST)
                }
                total = total.add(component.weight)
            }
            if (total.compareTo(BigDecimal.valueOf(100)) != 0) {
                throw AssessmentException(AssessmentError.INVALID_REQUEST)
            }
            return command.components.filterNotNull()
        }

        @JvmStatic
        private fun validateExamination(command: ExaminationCommand?): ExaminationCommand {
            if (command == null || command.institutionId == null || command.schemeId == null ||
                    command.courseId == null || command.termId == null || command.startsAt == null) {
                throw AssessmentException(AssessmentError.INVALID_REQUEST)
            }
            return command
        }

        @JvmStatic
        private fun validateMark(command: MarkCommand?): MarkCommand {
            if (command == null || command.institutionId == null || command.examinationId == null ||
                    command.studentId == null || command.mark == null || command.mark.signum() < 0) {
                throw AssessmentException(AssessmentError.INVALID_REQUEST)
            }
            return command
        }

        @JvmStatic
        private fun requireKey(key: String?): String {
            if (key == null || key.length < 8 || key.length > 128) {
                throw AssessmentException(AssessmentError.INVALID_REQUEST)
            }
            return key
        }

    }

    private data class MarkData(val markId: UUID?, val mark: BigDecimal, val state: String, val passMark: BigDecimal, val maxMark: BigDecimal)
    private data class MarkState(val markId: UUID, val state: String)
    private data class TraceContext(val correlationId: UUID, val traceparent: String)
}
