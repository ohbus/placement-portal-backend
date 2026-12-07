package com.subhrodip.placementportal.access

import io.micronaut.http.HttpResponse
import io.micronaut.http.MutableHttpResponse
import java.util.UUID

internal object PlatformContextValidator {
    private val TRACEPARENT = Regex("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")

    fun validate(correlationValue: String?, traceparent: String?): Validation =
        Validation(parseCorrelation(correlationValue), validTraceparent(traceparent))

    fun parseCorrelation(value: String?): UUID? = value?.takeUnless { it.isBlank() }?.let {
        runCatching { UUID.fromString(it) }.getOrNull()?.takeIf { id -> id.toString().equals(value, ignoreCase = true) }
    }

    fun malformed(context: Validation): MutableHttpResponse<*> = HttpResponse.badRequest<Any>()
        .contentType("application/problem+json")
        .body(PlatformProblemDetails.of(PlatformError.INVALID_REQUEST, context.correlationId))

    fun validTraceparent(value: String?): Boolean {
        if (value == null || !TRACEPARENT.matches(value)) return false
        val parts = value.split('-')
        if (parts[0] == "ff" || parts[1].all { it == '0' } || parts[2].all { it == '0' }) return false
        return parts[0] != "00" || parts.size == 4
    }

    data class Validation(val correlationId: UUID?, val traceparentValid: Boolean) {
        fun valid(): Boolean = correlationId != null && traceparentValid
    }
}
