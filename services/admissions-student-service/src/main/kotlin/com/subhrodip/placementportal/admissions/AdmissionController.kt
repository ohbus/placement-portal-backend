package com.subhrodip.placementportal.admissions

import com.subhrodip.placementportal.errors.ProblemDetails
import com.subhrodip.placementportal.errors.ProblemDetailsFactory
import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import java.util.UUID

@Controller("/api/v1")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
class AdmissionController(private val service: AdmissionService) {
    @Post("/admissions/cycles")
    fun createCycle(authentication: Authentication?, @Header("Idempotency-Key") idempotencyKey: String,
                    @Header("X-Access-Reason") @Nullable reason: String?,
                    @Header("X-Correlation-Id") @Nullable correlation: String?,
                    @Body command: AdmissionCycleCommand): HttpResponse<*> = execute(correlation) {
        HttpResponse.created(service.createCycle(authentication, command, idempotencyKey, reason, correlationId(correlation)))
    }

    @Post("/applications")
    fun submit(authentication: Authentication?, @Header("Idempotency-Key") idempotencyKey: String,
               @Header("X-Access-Reason") @Nullable reason: String?,
               @Header("X-Correlation-Id") @Nullable correlation: String?,
               @Header("traceparent") @Nullable traceparent: String?,
               @Body command: ApplicationCommand): HttpResponse<*> = execute(correlation) {
        HttpResponse.created(service.submit(authentication, command, idempotencyKey, reason, correlationId(correlation), traceparent))
    }

    @Get("/applications/{applicationId}")
    fun get(authentication: Authentication?, @PathVariable applicationId: UUID,
            @Header("X-Access-Reason") @Nullable reason: String?,
            @Header("X-Correlation-Id") @Nullable correlation: String?): HttpResponse<*> = execute(correlation) {
        HttpResponse.ok(service.get(authentication, institutionFrom(authentication), applicationId, reason))
    }

    @Post("/enrolments")
    fun enrol(authentication: Authentication?, @Header("Idempotency-Key") idempotencyKey: String,
              @Header("X-Access-Reason") @Nullable reason: String?,
              @Header("X-Correlation-Id") @Nullable correlation: String?,
              @Header("traceparent") @Nullable traceparent: String?,
              @Body command: EnrolmentCommand): HttpResponse<*> = execute(correlation) {
        HttpResponse.created(service.enrol(authentication, command, idempotencyKey, reason, correlationId(correlation), traceparent))
    }

    fun enrol(authentication: Authentication?, idempotencyKey: String, reason: String?, correlation: String?, command: EnrolmentCommand): HttpResponse<*> =
        enrol(authentication, idempotencyKey, reason, correlation, null, command)

    @Post("/applications/{applicationId}/transitions")
    fun transition(authentication: Authentication?, @PathVariable applicationId: UUID,
                   @Header("Idempotency-Key") idempotencyKey: String,
                   @Header("X-Access-Reason") @Nullable reason: String?,
                   @Header("X-Correlation-Id") @Nullable correlation: String?,
                   @Header("traceparent") @Nullable traceparent: String?,
                   @Body command: ApplicationTransitionCommand): HttpResponse<*> = execute(correlation) {
        HttpResponse.ok(service.transition(authentication, applicationId, command, idempotencyKey, reason, correlationId(correlation), traceparent))
    }

    fun transition(authentication: Authentication?, applicationId: UUID, idempotencyKey: String, reason: String?, correlation: String?, command: ApplicationTransitionCommand): HttpResponse<*> =
        transition(authentication, applicationId, idempotencyKey, reason, correlation, null, command)

    private fun institutionFrom(authentication: Authentication?): UUID = try {
        UUID.fromString(authentication?.attributes?.get("institution_id")?.toString()
            ?: throw AdmissionException(AdmissionError.ACCESS_DENIED))
    } catch (_: IllegalArgumentException) {
        throw AdmissionException(AdmissionError.ACCESS_DENIED)
    }

    private fun correlationId(value: String?): UUID = if (value.isNullOrBlank()) UUID.randomUUID() else try {
        UUID.fromString(value)
    } catch (_: IllegalArgumentException) {
        throw AdmissionException(AdmissionError.INVALID_REQUEST)
    }

    private fun execute(correlation: String?, work: () -> HttpResponse<*>): HttpResponse<*> = try {
        work()
    } catch (exception: AdmissionException) {
        val problem: ProblemDetails = PROBLEMS.create(exception.error().definition(), correlationIdOrRandom(correlation))
        HttpResponse.status<Any>(exception.error().status()).contentType("application/problem+json").body(problem)
    } catch (_: RuntimeException) {
        val problem = PROBLEMS.create(AdmissionError.UNEXPECTED.definition(), correlationIdOrRandom(correlation))
        HttpResponse.status<Any>(HttpStatus.INTERNAL_SERVER_ERROR).contentType("application/problem+json").body(problem)
    }

    private fun correlationIdOrRandom(value: String?): UUID = try { correlationId(value) } catch (_: AdmissionException) { UUID.randomUUID() }

    companion object {
        private val PROBLEMS = ProblemDetailsFactory()
    }
}
