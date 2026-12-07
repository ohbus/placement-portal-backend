package com.subhrodip.placementportal.gateway

import com.subhrodip.placementportal.errors.ErrorCatalog
import com.subhrodip.placementportal.errors.GovernedException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.util.UUID

internal class ProblemResponsesTest {
    @Test
    fun buildsCatalogBackedProblemAndPreservesCanonicalCorrelation() {
        val response = ProblemResponses.of(ErrorCatalog.ACCESS_DENIED, CORRELATION_ID)

        assertEquals(403, response.status.code)
        assertEquals("application/problem+json", response.contentType.orElseThrow().toString())
        assertEquals(CORRELATION_ID, response.headers["X-Correlation-Id"])
        assertEquals(UUID.fromString(CORRELATION_ID), response.body()!!.requestId())
        assertEquals(ErrorCatalog.ACCESS_DENIED.errorName(), response.body()!!.errorName())
    }

    @Test
    fun governedExceptionUsesItsCatalogIdentity() {
        val response = ProblemResponses.of(GovernedException(ErrorCatalog.REASON_REQUIRED), CORRELATION_ID)

        assertEquals(422, response.status.code)
        assertEquals(ErrorCatalog.REASON_REQUIRED.errorName(), response.body()!!.errorName())
    }

    @Test
    fun invalidOrMissingCorrelationIdsAreReplacedWithFreshUuid() {
        for (value in arrayOf(null, "", "  ", "not-a-uuid")) {
            val response = ProblemResponses.of(ErrorCatalog.INVALID_TOKEN, value)

            assertNotNull(response.headers["X-Correlation-Id"])
            assertEquals(response.body()!!.requestId().toString(), response.headers["X-Correlation-Id"])
        }
    }

    @Test
    fun parseAcceptsCanonicalUuidAndRejectsNonCanonicalForms() {
        val expected = UUID.fromString(CORRELATION_ID)

        assertEquals(expected, ProblemResponses.parse(CORRELATION_ID))
        assertNotEquals(UUID.fromString("0-0-0-0-1"), ProblemResponses.parse("0-0-0-0-1"))
        assertNotNull(ProblemResponses.parse("{$CORRELATION_ID}"))
        assertNotNull(ProblemResponses.parse(null))
    }

    companion object {
        private const val CORRELATION_ID = "00000000-0000-0000-0000-000000000099"
    }
}
