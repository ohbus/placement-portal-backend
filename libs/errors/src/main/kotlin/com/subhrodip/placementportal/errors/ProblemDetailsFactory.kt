package com.subhrodip.placementportal.errors

import java.time.Clock
import java.time.Instant
import java.util.UUID

class ProblemDetailsFactory(private val clock: Clock = Clock.systemUTC()) {
    fun create(definition: ErrorDefinition, requestId: UUID): ProblemDetails = create(definition, requestId, requestId, null, emptyList())
    fun create(exception: GovernedException, requestId: UUID): ProblemDetails = create(exception.definition, requestId, requestId, null, emptyList())
    fun create(definition: ErrorDefinition, requestId: UUID, correlationId: UUID?, instance: String?, violations: List<ProblemDetails.Violation>?): ProblemDetails {
        require(ErrorCatalog.contains(definition)) { "definition is not catalog-backed" }
        return ProblemDetails("https://contracts.placementportal.local/errors/${definition.errorName}", definition.title,
            definition.httpStatus, definition.safeDetail, instance, definition.code, definition.numericCode,
            definition.errorName, definition.source, requestId, Instant.now(clock), correlationId ?: requestId,
            definition.messageKey, violations ?: emptyList())
    }
}
