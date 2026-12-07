package com.subhrodip.placementportal.communication

import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.QueryValue
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import java.util.UUID

@Controller("/api/v1/notices")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
class NoticeController(private val noticeService: NoticeService) {
    @Post
    fun publish(authentication: Authentication?, @Header("Idempotency-Key") idempotencyKey: String?,
                @Header("X-Correlation-Id") correlationId: String?, @Header("traceparent") @Nullable traceparent: String?,
                @Header("X-Access-Reason") reason: String?, @Header("X-MFA-Assurance") mfa: String?,
                @Body command: NoticeCommand?): HttpResponse<*> = try {
        HttpResponse.created(noticeService.publish(authentication, idempotencyKey, correlationId, traceparent, reason, mfa, command))
    } catch (exception: NoticeException) { problem(exception.code) }

    fun publish(authentication: Authentication?, idempotencyKey: String?, correlationId: String?,
                reason: String?, mfa: String?, command: NoticeCommand?): HttpResponse<*> =
        publish(authentication, idempotencyKey, correlationId, null, reason, mfa, command)

    @Get("/{noticeId}")
    fun find(authentication: Authentication?, @PathVariable noticeId: UUID, @Header("X-Institution-Id") institutionId: UUID?,
             @Header("X-Access-Reason") reason: String?, @Header("X-MFA-Assurance") mfa: String?): HttpResponse<*> = try {
        HttpResponse.ok(noticeService.find(authentication, institutionId, noticeId, reason, mfa))
    } catch (exception: NoticeException) { problem(exception.code) }

    @Post("/{noticeId}/replay")
    fun replay(authentication: Authentication?, @PathVariable noticeId: UUID, @Header("X-Institution-Id") institutionId: UUID?,
               @Header("Idempotency-Key") idempotencyKey: String?, @Header("X-Access-Reason") reason: String?,
               @Header("X-MFA-Assurance") mfa: String?): HttpResponse<*> = try {
        HttpResponse.ok(noticeService.replay(authentication, institutionId, noticeId, idempotencyKey, reason, mfa))
    } catch (exception: NoticeException) { problem(exception.code) }

    @Get("/audit")
    fun searchAudit(authentication: Authentication?, @Header("X-Institution-Id") institutionId: UUID?,
                    @Header("X-Correlation-Id") correlationId: String?, @Header("traceparent") @Nullable traceparent: String?,
                    @Header("X-Access-Reason") reason: String?, @Header("X-MFA-Assurance") mfa: String?,
                    @QueryValue(defaultValue = "50") limit: Int, @QueryValue(defaultValue = "0") offset: Int): HttpResponse<*> = try {
        HttpResponse.ok(noticeService.searchAudit(authentication, institutionId, correlationId, traceparent, limit, offset, reason, mfa))
    } catch (exception: NoticeException) { problem(exception.code) }

    companion object {
        @JvmStatic
        fun problem(code: NoticeException.Code): HttpResponse<*> {
            val status = when (code) {
                NoticeException.Code.FORBIDDEN -> HttpStatus.FORBIDDEN
                NoticeException.Code.NOT_FOUND -> HttpStatus.NOT_FOUND
                NoticeException.Code.IDEMPOTENCY_CONFLICT -> HttpStatus.CONFLICT
                NoticeException.Code.STORAGE_UNAVAILABLE, NoticeException.Code.ADAPTER_UNAVAILABLE,
                NoticeException.Code.RETRY_EXHAUSTED -> HttpStatus.SERVICE_UNAVAILABLE
                NoticeException.Code.INVALID_REQUEST -> HttpStatus.UNPROCESSABLE_ENTITY
            }
            return HttpResponse.status<Any>(status).contentType("application/problem+json").body(
                mapOf("type" to "https://errors.placementportal.local/communication/${code.name.lowercase()}",
                    "title" to code.name, "status" to status.code)
            )
        }
    }
}
