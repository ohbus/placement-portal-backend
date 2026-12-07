package com.subhrodip.placementportal.finance

import io.micronaut.core.annotation.Nullable
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import io.micronaut.serde.annotation.Serdeable
import java.util.UUID
import java.util.function.Supplier

@Controller("/api/v1/finance")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
class FinanceController(private val service: FinanceService) {
    @Post("/fee-structures")
    fun feeStructure(authentication: Authentication?, @Header("Idempotency-Key") @Nullable key: String? = null, @Body @Nullable command: FeeStructureCommand?) =
        execute(Supplier { service.createFeeStructure(authentication, key, command) }, HttpStatus.CREATED)

    @Post("/demands")
    fun demand(authentication: Authentication?, @Header("Idempotency-Key") @Nullable key: String? = null, @Body @Nullable command: DemandCommand?) =
        execute(Supplier { service.createDemand(authentication, key, command) }, HttpStatus.CREATED)

    @Post("/eligibility")
    fun eligibility(authentication: Authentication?, @Header("Idempotency-Key") @Nullable key: String? = null, @Body @Nullable command: EligibilityCommand?) =
        execute(Supplier { service.setEligibility(authentication, key, command) }, HttpStatus.OK)

    @Post("/instalments")
    fun instalment(authentication: Authentication?, @Header("Idempotency-Key") @Nullable key: String? = null, @Body @Nullable command: InstalmentCommand?) =
        execute(Supplier { service.createInstalment(authentication, key, command) }, HttpStatus.CREATED)

    @Post("/payments")
    fun payment(
        authentication: Authentication?,
        @Header("Idempotency-Key") @Nullable key: String? = null,
        @Header("X-Correlation-Id") @Nullable correlation: String? = null,
        @Header("traceparent") @Nullable traceparent: String? = null,
        @Body @Nullable command: PaymentCommand?,
    ) = execute(Supplier { service.pay(authentication, key, command, correlationId(correlation), traceparent) }, HttpStatus.OK)

    @Post("/payments/callbacks")
    fun callback(
        authentication: Authentication?,
        @Header("Idempotency-Key") @Nullable key: String? = null,
        @Header("X-Correlation-Id") @Nullable correlation: String? = null,
        @Header("traceparent") @Nullable traceparent: String? = null,
        @Body @Nullable command: CallbackCommand?,
    ) = execute(Supplier { service.callback(authentication, key, command, correlationId(correlation), traceparent) }, HttpStatus.OK)

    @Post("/receipts")
    fun receipt(
        authentication: Authentication?,
        @Header("Idempotency-Key") @Nullable key: String? = null,
        @Header("X-Correlation-Id") @Nullable correlation: String? = null,
        @Header("traceparent") @Nullable traceparent: String? = null,
        @Body @Nullable command: ReceiptCommand?,
    ) = execute(Supplier { service.recordManualReceipt(authentication, key, command, correlationId(correlation), traceparent) }, HttpStatus.CREATED)

    @Post("/outbox/{eventId}/replay")
    fun replay(authentication: Authentication?, @PathVariable eventId: UUID, @Body @Nullable command: ReplayCommand?): HttpResponse<Any> = execute(Supplier {
        if (command?.institutionId == null) throw FinanceException(FinanceError.INVALID_REQUEST)
        service.replayOutbox(authentication, command.institutionId, eventId, command.reason)
        mapOf("status" to "PENDING")
    }, HttpStatus.OK)

    @Serdeable
    @JvmRecord
    data class ReplayCommand(val institutionId: UUID?, val reason: String?)

    companion object {
    @JvmStatic
    private fun execute(action: Supplier<Any?>, success: HttpStatus): HttpResponse<Any> = try {
        HttpResponse.status<Any>(success).body(action.get() ?: Unit)
    } catch (exception: FinanceException) {
        val status = when (exception.error) {
            FinanceError.FORBIDDEN -> HttpStatus.FORBIDDEN
            FinanceError.NOT_FOUND -> HttpStatus.NOT_FOUND
            FinanceError.IDEMPOTENCY_CONFLICT, FinanceError.CALLBACK_CONFLICT,
            FinanceError.QUARANTINED -> HttpStatus.CONFLICT
            FinanceError.STORAGE_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE
            else -> HttpStatus.UNPROCESSABLE_ENTITY
        }
        HttpResponse.status<Any>(status).contentType("application/problem+json").body(
            mapOf(
                "type" to "https://errors.placementportal.local/finance/${exception.error.name.lowercase()}",
                "title" to exception.error.name,
                "status" to status.code,
            ),
        )
    }

    @JvmStatic
    private fun correlationId(value: String?): UUID? = value?.takeIf { it.isNotBlank() }?.let {
        try { UUID.fromString(it) } catch (_: IllegalArgumentException) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
    }
    }
}
