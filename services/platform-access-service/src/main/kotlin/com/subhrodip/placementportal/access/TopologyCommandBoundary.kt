package com.subhrodip.placementportal.access

import io.micronaut.http.HttpResponse
import java.util.UUID

internal object TopologyCommandBoundary {
    fun hasRecentMfa(mfaAssurance: String?): Boolean = mfaAssurance == "MFA_RECENT"

    fun invalidMfa(correlationId: UUID?): HttpResponse<*> = HttpResponse.badRequest<Any>()
        .contentType("application/problem+json")
        .body(PlatformProblemDetails.of(PlatformError.INVALID_REQUEST, correlationId))
}
