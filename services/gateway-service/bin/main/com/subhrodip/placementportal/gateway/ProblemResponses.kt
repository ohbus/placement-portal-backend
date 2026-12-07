package com.subhrodip.placementportal.gateway

import com.subhrodip.placementportal.errors.ErrorDefinition
import com.subhrodip.placementportal.errors.GovernedException
import com.subhrodip.placementportal.errors.ProblemDetails
import com.subhrodip.placementportal.errors.ProblemDetailsFactory
import io.micronaut.http.HttpResponse
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.HttpStatus
import java.util.UUID

internal object ProblemResponses {
    private val factory = ProblemDetailsFactory()

    @JvmStatic
    fun of(definition: ErrorDefinition, correlationId: String?): MutableHttpResponse<ProblemDetails> {
        val requestId = parse(correlationId)
        return HttpResponse.status<ProblemDetails>(HttpStatus.valueOf(definition.httpStatus()))
            .contentType("application/problem+json")
            .header("X-Correlation-Id", requestId.toString())
            .body(factory.create(definition, requestId))
    }

    @JvmStatic
    fun of(exception: GovernedException, correlationId: String?): MutableHttpResponse<ProblemDetails> =
        of(exception.definition(), correlationId)

    @JvmStatic
    fun parse(value: String?): UUID = if (value.isNullOrBlank()) {
        UUID.randomUUID()
    } else {
        runCatching {
            val parsed = UUID.fromString(value)
            if (parsed.toString().equals(value, ignoreCase = true)) parsed else UUID.randomUUID()
        }.getOrElse { UUID.randomUUID() }
    }
}
