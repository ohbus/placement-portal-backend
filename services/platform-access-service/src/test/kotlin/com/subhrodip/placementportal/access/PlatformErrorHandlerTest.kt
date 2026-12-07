package com.subhrodip.placementportal.access

import com.subhrodip.placementportal.errors.ProblemDetails
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

internal class PlatformErrorHandlerTest {
    @Test
    fun handlersRejectInvalidContextAsMalformedWithoutUsingItForTheProblemId() {
        val request = HttpRequest.GET<Any>("/api/v1/topology/institutions")
            .header("X-Correlation-Id", "not-a-uuid")
            .header("traceparent", TRACEPARENT)

        val exceptionProblem = body(
            PlatformExceptionHandler().handle(request, PlatformException(PlatformError.AUTHORIZATION_DENIED))
        )
        val unexpectedProblem = body(
            PlatformUnexpectedExceptionHandler().handle(request, IllegalStateException("synthetic failure"))
        )

        assertEquals("MALFORMED_REQUEST", exceptionProblem.errorName())
        assertEquals("MALFORMED_REQUEST", unexpectedProblem.errorName())
        assertNotNull(exceptionProblem.requestId())
        assertNotNull(unexpectedProblem.requestId())
    }

    @Test
    fun handlersPreserveValidCorrelationForGovernedFailures() {
        val request = HttpRequest.GET<Any>("/api/v1/topology/institutions")
            .header("X-Correlation-Id", CORRELATION_ID)
            .header("traceparent", TRACEPARENT)

        val problem = body(
            PlatformExceptionHandler().handle(request, PlatformException(PlatformError.AUTHORIZATION_DENIED))
        )

        assertEquals("AUTHORIZATION_ERROR", problem.code())
        assertEquals(CORRELATION_ID, problem.requestId().toString())
        assertEquals(CORRELATION_ID, problem.correlationId().toString())
    }

    @Test
    fun unexpectedFailureDoesNotExposeExceptionDetails() {
        val request = HttpRequest.GET<Any>("/api/v1/topology/institutions")
            .header("X-Correlation-Id", CORRELATION_ID)
            .header("traceparent", TRACEPARENT)

        val problem = body(
            PlatformUnexpectedExceptionHandler().handle(
                request,
                IllegalStateException("secret SQL and token details")
            )
        )

        assertEquals("UNEXPECTED_INTERNAL_ERROR", problem.errorName())
        assertEquals("The operation could not be completed.", problem.detail())
    }

    companion object {
        private const val CORRELATION_ID = "00000000-0000-0000-0000-000000000010"
        private const val TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"

        private fun body(response: HttpResponse<*>): ProblemDetails = response.body() as ProblemDetails
    }
}
