package com.subhrodip.placementportal.academics;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

import java.util.Map;
import java.util.UUID;

@Controller("/api/v1/academics")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
public final class AcademicController {
    private final AcademicService service;

    public AcademicController(AcademicService service) {
        this.service = service;
    }

    @Post("/years")
    public HttpResponse<?> year(Authentication auth, @Header("Idempotency-Key") String key,
                                @Header("X-Access-Reason") @Nullable String reason,
                                @Header("X-Correlation-Id") @Nullable String correlation,
                                @Body YearCommand command) {
        return create(() -> service.createYear(auth, command, key, reason, correlationId(correlation)), correlation);
    }

    @Post("/terms")
    public HttpResponse<?> term(Authentication auth, @Header("Idempotency-Key") String key,
                                @Header("X-Access-Reason") @Nullable String reason,
                                @Header("X-Correlation-Id") @Nullable String correlation,
                                @Body TermCommand command) {
        return create(() -> service.createTerm(auth, command, key, reason, correlationId(correlation)), correlation);
    }

    @Post("/programmes")
    public HttpResponse<?> programme(Authentication auth, @Header("Idempotency-Key") String key,
                                     @Header("X-Access-Reason") @Nullable String reason,
                                     @Header("X-Correlation-Id") @Nullable String correlation,
                                     @Body ProgrammeCommand command) {
        return create(() -> service.createProgramme(auth, command, key, reason, correlationId(correlation)), correlation);
    }

    @Post("/curricula")
    public HttpResponse<?> curriculum(Authentication auth, @Header("Idempotency-Key") String key,
                                      @Header("X-Access-Reason") @Nullable String reason,
                                      @Header("X-Correlation-Id") @Nullable String correlation,
                                      @Body CurriculumCommand command) {
        return create(() -> service.createCurriculum(auth, command, key, reason, correlationId(correlation)), correlation);
    }

    @Post("/courses")
    public HttpResponse<?> course(Authentication auth, @Header("Idempotency-Key") String key,
                                  @Header("X-Access-Reason") @Nullable String reason,
                                  @Header("X-Correlation-Id") @Nullable String correlation,
                                  @Body CourseCommand command) {
        return create(() -> service.createCourse(auth, command, key, reason, correlationId(correlation)), correlation);
    }

    @Post("/offerings")
    public HttpResponse<?> offering(Authentication auth, @Header("Idempotency-Key") String key,
                                    @Header("X-Access-Reason") @Nullable String reason,
                                    @Header("X-Correlation-Id") @Nullable String correlation,
                                    @Body OfferingCommand command) {
        return create(() -> service.createOffering(auth, command, key, reason, correlationId(correlation)), correlation);
    }

    @Post("/registrations")
    public HttpResponse<?> registration(Authentication auth, @Header("Idempotency-Key") String key,
                                        @Header("X-Access-Reason") @Nullable String reason,
                                        @Header("X-Correlation-Id") @Nullable String correlation,
                                        @Body RegistrationCommand command) {
        return create(() -> service.register(auth, command, key, reason, correlationId(correlation)), correlation);
    }

    @Post("/attendance/sessions")
    public HttpResponse<?> session(Authentication auth, @Header("Idempotency-Key") String key,
                                   @Header("X-Access-Reason") @Nullable String reason,
                                   @Header("X-Correlation-Id") @Nullable String correlation,
                                   @Body SessionCommand command) {
        return create(() -> service.createSession(auth, command, key, reason, correlationId(correlation)), correlation);
    }

    @Post("/attendance/marks")
    public HttpResponse<?> mark(Authentication auth, @Header("Idempotency-Key") String key,
                                @Header("X-Access-Reason") @Nullable String reason,
                                @Header("X-Correlation-Id") @Nullable String correlation,
                                @Body MarkCommand command) {
        return create(() -> service.mark(auth, command, key, reason, correlationId(correlation)), correlation);
    }

    @Post("/attendance/sessions/{sessionId}/lock")
    public HttpResponse<?> lock(Authentication auth, @PathVariable UUID sessionId,
                                @Header("X-Institution-Id") UUID institutionId,
                                @Header("Idempotency-Key") String key,
                                @Header("X-Access-Reason") @Nullable String reason,
                                @Header("X-Correlation-Id") @Nullable String correlation) {
        return create(() -> service.lockSession(auth, institutionId, sessionId, key, reason, correlationId(correlation)), correlation);
    }

    @Post("/attendance/corrections")
    public HttpResponse<?> correction(Authentication auth, @Header("Idempotency-Key") String key,
                                      @Header("X-Access-Reason") @Nullable String reason,
                                      @Header("X-Correlation-Id") @Nullable String correlation,
                                      @Body CorrectionCommand command) {
        return create(() -> service.correct(auth, command, key, reason, correlationId(correlation)), correlation);
    }

    @Get("/attendance/shortages/{studentId}")
    public HttpResponse<?> shortage(Authentication auth, @PathVariable UUID studentId,
                                    @Header("X-Institution-Id") UUID institutionId,
                                    @Header("X-Access-Reason") @Nullable String reason) {
        try {
            return HttpResponse.ok(Map.of("student_id", studentId, "absent_sessions",
                    service.shortage(auth, institutionId, studentId, reason)));
        } catch (AcademicException exception) {
            return problem(exception);
        }
    }

    @Get("/attendance/shortages/{studentId}/report")
    public HttpResponse<?> shortageReport(Authentication auth, @PathVariable UUID studentId,
                                          @Header("X-Institution-Id") UUID institutionId,
                                          @Header("X-Access-Reason") @Nullable String reason,
                                          @QueryValue("minimum_percentage") @Nullable Integer minimumPercentage,
                                          @QueryValue("window_days") @Nullable Integer windowDays) {
        try {
            if (minimumPercentage == null || windowDays == null) {
                throw new AcademicException("ACADEMIC_INVALID_REQUEST", "attendance policy is required");
            }
            AttendanceReport report = service.shortageReport(auth, institutionId, studentId, reason,
                    new AttendancePolicy(minimumPercentage, windowDays));
            return HttpResponse.ok(Map.of("student_id", studentId, "total_sessions", report.totalSessions(),
                    "attended_sessions", report.attendedSessions(), "absent_sessions", report.absentSessions(),
                    "attendance_percent", report.attendancePercent(), "shortage", report.shortage()));
        } catch (IllegalArgumentException exception) {
            return problem(new AcademicException("ACADEMIC_INVALID_REQUEST", "attendance policy is invalid"));
        } catch (AcademicException exception) {
            return problem(exception);
        }
    }

    private static HttpResponse<?> create(Work work, String correlation) {
        try {
            return HttpResponse.created(work.run());
        } catch (AcademicException exception) {
            return problem(exception);
        }
    }

    private static HttpResponse<?> problem(AcademicException exception) {
        HttpStatus status = switch (exception.code()) {
            case "ACADEMIC_ACCESS_DENIED", "ACADEMIC_SCOPE_DENIED", "FACULTY_ASSIGNMENT_DENIED", "ACADEMIC_MFA_REQUIRED" -> HttpStatus.FORBIDDEN;
            case "ACADEMIC_IDEMPOTENCY_CONFLICT", "ACADEMIC_IDEMPOTENCY_IN_PROGRESS", "REGISTRATION_DUPLICATE" -> HttpStatus.CONFLICT;
            case "ACADEMIC_REFERENCE_INVALID", "REGISTRATION_CAPACITY_EXCEEDED", "REGISTRATION_OFFERING_INVALID",
                    "ATTENDANCE_SESSION_LOCKED", "ATTENDANCE_STUDENT_INVALID", "ATTENDANCE_MARK_NOT_FOUND" -> HttpStatus.UNPROCESSABLE_ENTITY;
            default -> HttpStatus.BAD_REQUEST;
        };
        return HttpResponse.status(status).contentType("application/problem+json")
                .body(Map.of("type", "https://errors.placementportal.local/academics/" + exception.code().toLowerCase(),
                        "title", exception.code(), "status", status.getCode(), "detail", exception.getMessage()));
    }

    private static UUID correlationId(String value) {
        if (value == null || value.isBlank()) return UUID.randomUUID();
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException exception) {
            throw new AcademicException("ACADEMIC_INVALID_REQUEST", "correlation id is invalid");
        }
    }

    @FunctionalInterface
    private interface Work {
        Object run();
    }
}
