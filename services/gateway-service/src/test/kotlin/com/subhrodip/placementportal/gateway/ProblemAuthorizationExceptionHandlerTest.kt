package com.subhrodip.placementportal.gateway

import com.subhrodip.placementportal.errors.ProblemDetails
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.authentication.AuthorizationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

internal class ProblemAuthorizationExceptionHandlerTest {
    @Test
    fun forbiddenAuthorizationIsAccessDeniedEvenWithoutToken() {
        val response = handle(
            HttpRequest.GET<Any>("/api/v1/health"),
            AuthorizationException(Authentication.build("synthetic-subject", emptyList(), emptyMap()))
        )

        assertEquals(403, response.status.code)
        assertEquals("ACCESS_DENIED", body(response).errorName())
    }

    @Test
    fun missingTokenRequiresAuthentication() {
        val response = handle(
            HttpRequest.GET<Any>("/api/v1/health"),
            AuthorizationException(null)
        )

        assertEquals(401, response.status.code)
        assertEquals("AUTHENTICATION_REQUIRED", body(response).errorName())
    }

    @Test
    fun presentedTokenMapsNonForbiddenAuthorizationToInvalidToken() {
        val response = handle(
            HttpRequest.GET<Any>("/api/v1/health")
                .header("Authorization", "Bearer synthetic-invalid")
                .header("X-Correlation-Id", CORRELATION_ID),
            AuthorizationException(null)
        )

        assertEquals(401, response.status.code)
        assertEquals("INVALID_TOKEN", body(response).errorName())
        assertEquals(CORRELATION_ID, response.headers["X-Correlation-Id"])
    }

    companion object {
        private const val CORRELATION_ID = "00000000-0000-0000-0000-000000000098"

        private fun handle(request: HttpRequest<*>, exception: AuthorizationException): MutableHttpResponse<*> =
            ProblemAuthorizationExceptionHandler().handle(request, exception)

        private fun body(response: MutableHttpResponse<*>): ProblemDetails = response.body() as ProblemDetails
    }
}
