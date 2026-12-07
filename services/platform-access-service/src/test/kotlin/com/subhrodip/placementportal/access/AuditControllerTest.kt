package com.subhrodip.placementportal.access

import io.micronaut.http.HttpResponse
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

internal class AuditControllerTest {
    @Test
    fun malformedContextStopsBeforeSearch() {
        assertEquals(400, search(AuditController(StubSearch(null)), "bad").code())
    }

    @Test
    fun returnsSuccessfulPage() {
        val service = StubSearch(null)
        assertEquals(200, search(AuditController(service), null).code())
        assertFalse(service.denied)
    }

    @Test
    fun auditsAuthorizationDenialsButNotMalformedRequestsOrTokens() {
        for (error in arrayOf(
            PlatformError.INVALID_TOKEN,
            PlatformError.INVALID_REQUEST,
            PlatformError.MFA_REQUIRED,
            PlatformError.AUTHORIZATION_DENIED
        )) {
            val service = StubSearch(AuthorizationService.AccessDeniedException(error))
            val response = search(AuditController(service), null)
            assertEquals(error.status().code, response.code())
            assertEquals(error != PlatformError.INVALID_TOKEN && error != PlatformError.INVALID_REQUEST, service.denied)
            assertTrue(response.contentType.orElseThrow().toString().contains("application/problem+json"))
        }
    }

    @Test
    fun mapsServiceFailureToProblemResponse() {
        val service = StubSearch(PlatformException(PlatformError.DATABASE_UNAVAILABLE))
        assertEquals(503, search(AuditController(service), null).code())
        assertFalse(service.denied)
    }

    private class StubSearch(private val failure: RuntimeException?) : AuditSearchService(
        AuditJdbcFixture().dataSource(),
        AuthorizationService(AuditJdbcFixture().dataSource(), "synthetic")
    ) {
        var denied: Boolean = false

        override fun search(
            authentication: Authentication,
            requestedLimit: Int,
            cursor: String?,
            fromValue: String?,
            toValue: String?,
            actorIssuer: String?,
            actorSubject: String?,
            action: String?,
            outcome: String?,
            correlationId: UUID?,
            traceparent: String?,
            institutionId: UUID?,
            scope: String?,
            reason: String?,
            requestCorrelation: UUID,
            requestTraceparent: String?
        ): AuditPage {
            if (failure != null) throw failure
            return AuditPage(emptyList(), requestedLimit, null, false)
        }

        override fun recordDenied(
            authentication: Authentication,
            reason: String?,
            correlationId: UUID,
            traceparent: String?
        ) {
            denied = true
        }
    }

    companion object {
        private val DUMMY_AUTH = Authentication.build("synthetic", emptyList(), emptyMap())

        private fun search(controller: AuditController, correlation: String?): HttpResponse<*> {
            return controller.search(
                DUMMY_AUTH,
                25,
                null,
                "from",
                "to",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                "synthetic review",
                correlation ?: "00000000-0000-0000-0000-000000000001",
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
            )
        }
    }
}
