package com.subhrodip.placementportal.audit.privacy

import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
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
import java.util.Locale
import java.util.UUID

@Controller("/api/v1")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
class PrivacyController(private val service: PrivacyRuntimeService) {
    @Post("/privacy/verifications")
    fun verify(
        @Body @Nullable command: PrivacyDtos.VerificationCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> =
        try {
            HttpResponse.created(
                service.verify(command, idempotencyKey, authentication, correlationId ?: UUID.randomUUID()),
            )
        } catch (exception: PrivacyRuntimeException) {
            problem(exception)
        }

    @Post("/privacy/requests/access")
    fun access(
        @Body @Nullable command: PrivacyDtos.RequestCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = submit("ACCESS", command, idempotencyKey, correlationId, authentication)

    @Post("/privacy/requests/portability")
    fun portability(
        @Body @Nullable command: PrivacyDtos.RequestCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = submit("PORTABILITY", command, idempotencyKey, correlationId, authentication)

    @Post("/privacy/requests/rectification")
    fun rectification(
        @Body @Nullable command: PrivacyDtos.RequestCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = submit("RECTIFICATION", command, idempotencyKey, correlationId, authentication)

    @Post("/privacy/requests/restriction")
    fun restriction(
        @Body @Nullable command: PrivacyDtos.RequestCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = submit("RESTRICTION", command, idempotencyKey, correlationId, authentication)

    @Post("/privacy/requests/objection")
    fun objection(
        @Body @Nullable command: PrivacyDtos.RequestCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = submit("OBJECTION", command, idempotencyKey, correlationId, authentication)

    @Post("/privacy/requests/erasure-anonymization")
    fun erasure(
        @Body @Nullable command: PrivacyDtos.RequestCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = submit("ERASURE", command, idempotencyKey, correlationId, authentication)

    private fun submit(
        type: String,
        command: PrivacyDtos.RequestCommand?,
        idempotencyKey: String?,
        correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> =
        try {
            val requestType = PrivacyOperations.RequestType.valueOf(
                type.replace('-', '_').uppercase(Locale.ROOT),
            )
            HttpResponse.created(
                service.submit(
                    requestType,
                    command,
                    idempotencyKey,
                    authentication,
                    correlationId ?: UUID.randomUUID(),
                ),
            )
        } catch (_: IllegalArgumentException) {
            problem(
                PrivacyRuntimeException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INVALID_PRIVACY_REQUEST",
                    "unsupported privacy request type",
                ),
            )
        } catch (exception: PrivacyRuntimeException) {
            problem(exception)
        }

    @Post("/privacy/consents/withdraw")
    fun withdrawConsent(
        @Body @Nullable command: PrivacyDtos.ConsentWithdrawalCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> =
        try {
            HttpResponse.ok(
                service.withdrawConsent(command, authentication, idempotencyKey, correlationId ?: UUID.randomUUID()),
            )
        } catch (exception: PrivacyRuntimeException) {
            problem(exception)
        }

    @Get("/privacy/requests/{requestId}")
    fun status(
        @PathVariable requestId: UUID,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> =
        try {
            HttpResponse.ok(service.status(requestId, authentication, correlationId ?: UUID.randomUUID()))
        } catch (exception: PrivacyRuntimeException) {
            problem(exception)
        }

    @Post("/admin/privacy/requests/{requestId}/approve")
    fun approve(
        @PathVariable requestId: UUID,
        @Body @Nullable command: PrivacyDtos.AdminCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = decide(requestId, true, command, idempotencyKey, reason, correlationId, authentication)

    @Post("/admin/privacy/requests/{requestId}/reject")
    fun reject(
        @PathVariable requestId: UUID,
        @Body @Nullable command: PrivacyDtos.AdminCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = decide(requestId, false, command, idempotencyKey, reason, correlationId, authentication)

    private fun decide(
        requestId: UUID,
        approve: Boolean,
        command: PrivacyDtos.AdminCommand?,
        idempotencyKey: String?,
        reason: String?,
        correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> =
        try {
            HttpResponse.ok(
                service.decide(
                    requestId,
                    approve,
                    command,
                    authentication,
                    reason,
                    correlationId ?: UUID.randomUUID(),
                    idempotencyKey,
                ),
            )
        } catch (exception: PrivacyRuntimeException) {
            problem(exception)
        }

    @Post("/admin/privacy/requests/{requestId}/export")
    fun export(
        @PathVariable requestId: UUID,
        @Body @Nullable command: PrivacyDtos.ExportCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> =
        try {
            HttpResponse.created(
                service.export(
                    requestId,
                    command,
                    authentication,
                    reason,
                    idempotencyKey,
                    correlationId ?: UUID.randomUUID(),
                ),
            )
        } catch (exception: PrivacyRuntimeException) {
            problem(exception)
        }

    @Get("/privacy/requests/{requestId}/artifacts/{artifactId}")
    fun download(
        @PathVariable requestId: UUID,
        @PathVariable artifactId: UUID,
        @Header("X-Download-Capability") @Nullable capability: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> =
        try {
            HttpResponse.ok(
                service.download(requestId, artifactId, capability, authentication, correlationId ?: UUID.randomUUID()),
            ).contentType(MediaType.of("application/octet-stream"))
        } catch (exception: PrivacyRuntimeException) {
            problem(exception)
        }

    @Post("/admin/privacy/notices")
    fun notices(
        @Body @Nullable command: PrivacyDtos.GovernanceCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = governance("privacy-notices", command, idempotencyKey, reason, correlationId, authentication)

    @Post("/admin/privacy/policies")
    fun policies(
        @Body @Nullable command: PrivacyDtos.GovernanceCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = governance("privacy-policies", command, idempotencyKey, reason, correlationId, authentication)

    @Post("/admin/privacy/retention-policies")
    fun retentionPolicies(
        @Body @Nullable command: PrivacyDtos.GovernanceCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> =
        governance("privacy-retention-policies", command, idempotencyKey, reason, correlationId, authentication)

    @Post("/admin/privacy/holds")
    fun holds(
        @Body @Nullable command: PrivacyDtos.GovernanceCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = governance("privacy-holds", command, idempotencyKey, reason, correlationId, authentication)

    @Post("/admin/privacy/transfers")
    fun transfers(
        @Body @Nullable command: PrivacyDtos.GovernanceCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = governance("privacy-transfers", command, idempotencyKey, reason, correlationId, authentication)

    @Post("/admin/privacy/processing-activities")
    fun processingActivities(
        @Body @Nullable command: PrivacyDtos.GovernanceCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> =
        governance("privacy-processing-activities", command, idempotencyKey, reason, correlationId, authentication)

    @Post("/admin/privacy/dpias")
    fun dpias(
        @Body @Nullable command: PrivacyDtos.GovernanceCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = governance("privacy-dpias", command, idempotencyKey, reason, correlationId, authentication)

    @Post("/admin/privacy/breaches")
    fun breaches(
        @Body @Nullable command: PrivacyDtos.GovernanceCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> = governance("privacy-breaches", command, idempotencyKey, reason, correlationId, authentication)

    @Post("/admin/privacy/data-inventory")
    fun dataInventory(
        @Body @Nullable command: PrivacyDtos.GovernanceCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> =
        governance("privacy-data-inventory", command, idempotencyKey, reason, correlationId, authentication)

    @Post("/admin/privacy/consent-records")
    fun consentRecords(
        @Body @Nullable command: PrivacyDtos.GovernanceCommand?,
        @Header("Idempotency-Key") @Nullable idempotencyKey: String?,
        @Header("X-Access-Reason") @Nullable reason: String?,
        @Header("X-Correlation-Id") @Nullable correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> =
        governance("privacy-consent-records", command, idempotencyKey, reason, correlationId, authentication)

    private fun governance(
        operation: String,
        command: PrivacyDtos.GovernanceCommand?,
        idempotencyKey: String?,
        reason: String?,
        correlationId: UUID?,
        authentication: Authentication?,
    ): HttpResponse<*> =
        try {
            HttpResponse.created(
                service.governance(
                    operation,
                    command,
                    authentication,
                    reason,
                    idempotencyKey,
                    correlationId ?: UUID.randomUUID(),
                ),
            )
        } catch (exception: PrivacyRuntimeException) {
            problem(exception)
        }

    private companion object {
        private fun problem(exception: PrivacyRuntimeException): HttpResponse<*> =
            HttpResponse.status<Any>(exception.status())
                .contentType(MediaType.of("application/problem+json"))
                .body(
                    mapOf(
                        "type" to "https://errors.placementportal.local/${exception.code()}",
                        "title" to exception.code(),
                        "status" to exception.status().code,
                        "code" to exception.code(),
                        "detail" to exception.message,
                    ),
                )
    }
}
