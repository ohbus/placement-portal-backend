package com.subhrodip.placementportal.access

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.util.UUID

internal class PlatformProblemDetailsTest {
    @Test
    fun preservesProvidedCorrelationId() {
        val correlationId = UUID.fromString("00000000-0000-0000-0000-000000000201")

        val problem = PlatformProblemDetails.of(PlatformError.AUTHORIZATION_DENIED, correlationId)

        assertEquals(correlationId, problem.requestId())
        assertEquals(correlationId, problem.correlationId())
    }

    @Test
    fun generatesResponseIdentityWhenCorrelationIsUnavailable() {
        val problem = PlatformProblemDetails.of(PlatformError.INVALID_REQUEST, null)

        assertNotNull(problem.requestId())
        assertNotNull(problem.correlationId())
        assertEquals(problem.requestId(), problem.correlationId())
        assertNotEquals(UUID.fromString("00000000-0000-0000-0000-000000000000"), problem.requestId())
    }
}
