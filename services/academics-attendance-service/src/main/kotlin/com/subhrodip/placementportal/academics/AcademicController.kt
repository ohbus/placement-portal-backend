package com.subhrodip.placementportal.academics

import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.*
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import java.util.UUID

@Controller("/api/v1/academics")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
class AcademicController(private val service: AcademicService) {
    @Post("/years") fun year(auth: Authentication, @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") @Nullable reason: String?, @Header("X-Correlation-Id") @Nullable correlation: String?, @Body command: YearCommand) = create({ service.createYear(auth, command, key, reason, correlationId(correlation)) })
    @Post("/terms") fun term(auth: Authentication, @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") @Nullable reason: String?, @Header("X-Correlation-Id") @Nullable correlation: String?, @Body command: TermCommand) = create({ service.createTerm(auth, command, key, reason, correlationId(correlation)) })
    @Post("/programmes") fun programme(auth: Authentication, @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") @Nullable reason: String?, @Header("X-Correlation-Id") @Nullable correlation: String?, @Body command: ProgrammeCommand) = create({ service.createProgramme(auth, command, key, reason, correlationId(correlation)) })
    @Post("/curricula") fun curriculum(auth: Authentication, @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") @Nullable reason: String?, @Header("X-Correlation-Id") @Nullable correlation: String?, @Body command: CurriculumCommand) = create({ service.createCurriculum(auth, command, key, reason, correlationId(correlation)) })
    @Post("/courses") fun course(auth: Authentication, @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") @Nullable reason: String?, @Header("X-Correlation-Id") @Nullable correlation: String?, @Body command: CourseCommand) = create({ service.createCourse(auth, command, key, reason, correlationId(correlation)) })
    @Post("/offerings") fun offering(auth: Authentication, @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") @Nullable reason: String?, @Header("X-Correlation-Id") @Nullable correlation: String?, @Body command: OfferingCommand) = create({ service.createOffering(auth, command, key, reason, correlationId(correlation)) })
    @Post("/registrations") fun registration(auth: Authentication, @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") @Nullable reason: String?, @Header("X-Correlation-Id") @Nullable correlation: String?, @Body command: RegistrationCommand) = create({ service.register(auth, command, key, reason, correlationId(correlation)) })
    @Post("/attendance/sessions") fun session(auth: Authentication, @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") @Nullable reason: String?, @Header("X-Correlation-Id") @Nullable correlation: String?, @Body command: SessionCommand) = create({ service.createSession(auth, command, key, reason, correlationId(correlation)) })
    @Post("/attendance/marks") fun mark(auth: Authentication, @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") @Nullable reason: String?, @Header("X-Correlation-Id") @Nullable correlation: String?, @Body command: MarkCommand) = create({ service.mark(auth, command, key, reason, correlationId(correlation)) })
    @Post("/attendance/sessions/{sessionId}/lock") fun lock(auth: Authentication, @PathVariable sessionId: UUID, @Header("X-Institution-Id") institutionId: UUID, @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") @Nullable reason: String?, @Header("X-Correlation-Id") @Nullable correlation: String?) = create({ service.lockSession(auth, institutionId, sessionId, key, reason, correlationId(correlation)) })
    @Post("/attendance/corrections") fun correction(auth: Authentication, @Header("Idempotency-Key") key: String, @Header("X-Access-Reason") @Nullable reason: String?, @Header("X-Correlation-Id") @Nullable correlation: String?, @Body command: CorrectionCommand) = create({ service.correct(auth, command, key, reason, correlationId(correlation)) })

    @Get("/attendance/shortages/{studentId}")
    fun shortage(auth: Authentication, @PathVariable studentId: UUID, @Header("X-Institution-Id") institutionId: UUID, @Header("X-Access-Reason") @Nullable reason: String?): HttpResponse<Any> = try { HttpResponse.ok(mapOf("student_id" to studentId, "absent_sessions" to service.shortage(auth, institutionId, studentId, reason))) } catch (e: AcademicException) { problem(e) } catch (_: RuntimeException) { unexpectedProblem() }

    @Get("/attendance/shortages/{studentId}/report")
    fun shortageReport(auth: Authentication, @PathVariable studentId: UUID, @Header("X-Institution-Id") institutionId: UUID, @Header("X-Access-Reason") @Nullable reason: String?, @QueryValue("minimum_percentage") @Nullable minimumPercentage: Int?, @QueryValue("window_days") @Nullable windowDays: Int?): HttpResponse<Any> = try {
        if (minimumPercentage == null || windowDays == null) throw AcademicException("ACADEMIC_INVALID_REQUEST", "attendance policy is required")
        val report = service.shortageReport(auth, institutionId, studentId, reason, AttendancePolicy(minimumPercentage, windowDays))
        HttpResponse.ok(mapOf("student_id" to studentId, "total_sessions" to report.totalSessions(), "attended_sessions" to report.attendedSessions(), "absent_sessions" to report.absentSessions(), "attendance_percent" to report.attendancePercent(), "shortage" to report.shortage()))
    } catch (_: IllegalArgumentException) { problem(AcademicException("ACADEMIC_INVALID_REQUEST", "attendance policy is invalid")) } catch (e: AcademicException) { problem(e) } catch (_: RuntimeException) { unexpectedProblem() }

    private fun create(work: () -> Any): HttpResponse<Any> = try { HttpResponse.created(work()) } catch (e: AcademicException) { problem(e) } catch (_: RuntimeException) { unexpectedProblem() }
    private fun problem(e: AcademicException): HttpResponse<Any> {
        val status = when (e.code()) {
            "ACADEMIC_ACCESS_DENIED", "ACADEMIC_SCOPE_DENIED", "FACULTY_ASSIGNMENT_DENIED", "ACADEMIC_MFA_REQUIRED" -> HttpStatus.FORBIDDEN
            "ACADEMIC_IDEMPOTENCY_CONFLICT", "ACADEMIC_IDEMPOTENCY_IN_PROGRESS", "REGISTRATION_DUPLICATE" -> HttpStatus.CONFLICT
            "ACADEMIC_REFERENCE_INVALID", "ACADEMIC_REASON_REQUIRED", "REGISTRATION_CAPACITY_EXCEEDED", "REGISTRATION_OFFERING_INVALID", "ATTENDANCE_SESSION_LOCKED", "ATTENDANCE_STUDENT_INVALID", "ATTENDANCE_MARK_NOT_FOUND" -> HttpStatus.UNPROCESSABLE_ENTITY
            "ACADEMIC_DATABASE_UNAVAILABLE" -> HttpStatus.SERVICE_UNAVAILABLE
            "ACADEMIC_SERIALIZATION_FAILED" -> HttpStatus.INTERNAL_SERVER_ERROR
            else -> HttpStatus.BAD_REQUEST
        }
        return HttpResponse.status<Any>(status).contentType("application/problem+json").body(mapOf("type" to "https://errors.placementportal.local/academics/${e.code().lowercase()}", "title" to e.code(), "status" to status.code, "detail" to e.message))
    }
    private fun unexpectedProblem(): HttpResponse<Any> = HttpResponse.status<Any>(HttpStatus.INTERNAL_SERVER_ERROR).contentType("application/problem+json").body(mapOf("type" to "https://errors.placementportal.local/academics/academic_unexpected_error", "title" to "ACADEMIC_UNEXPECTED_ERROR", "status" to HttpStatus.INTERNAL_SERVER_ERROR.code, "detail" to "unexpected error"))
    private fun correlationId(value: String?): UUID = if (value.isNullOrBlank()) UUID.randomUUID() else try { UUID.fromString(value) } catch (_: IllegalArgumentException) { throw AcademicException("ACADEMIC_INVALID_REQUEST", "correlation id is invalid") }
}
