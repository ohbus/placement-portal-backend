package com.subhrodip.placementportal.access

import com.fasterxml.jackson.databind.ObjectMapper
import com.subhrodip.placementportal.errors.ProblemDetails
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.util.UUID

internal class InstitutionControllerTest {
    @Test
    fun returnsSuccessfulPagesWithDefaultAndExplicitLimits() {
        val service = StubService()
        val controller = InstitutionController(service)
        assertSame(service.page, controller.list(DUMMY_AUTH, CORRELATION, TRACE, "support review", null, null).body())
        assertEquals(25, service.limit)
        assertSame(service.page, controller.list(DUMMY_AUTH, CORRELATION, TRACE, "support review", 7, "cursor").body())
        assertEquals(7, service.limit)
        assertEquals("cursor", service.cursor)
    }

    @Test
    fun rejectsMalformedContextAndMissingMfaBeforeCallingService() {
        val controller = InstitutionController(StubService())
        assertEquals(400, controller.list(DUMMY_AUTH, "invalid", TRACE, "support review", 1, null).code())
        assertEquals(400, controller.create(DUMMY_AUTH, "synthetic-key", "invalid", TRACE, COMMAND).code())
        assertEquals(400, controller.create(DUMMY_AUTH, "synthetic-key", CORRELATION, TRACE, null).code())
        assertEquals(
            400,
            controller.create(
                DUMMY_AUTH,
                "synthetic-key",
                CORRELATION,
                TRACE,
                InstitutionCommand("Synthetic", "UNIVERSITY", null, "support", null)
            ).code()
        )
    }

    @Test
    fun returnsCreatedInstitution() {
        val service = StubService()
        val response = InstitutionController(service).create(DUMMY_AUTH, "synthetic-key", CORRELATION, TRACE, COMMAND)
        assertEquals(201, response.code())
        assertSame(service.institution, response.body())
    }

    @Test
    fun mapsListDenialsAndAuditsOnlyAuthenticatedDenials() {
        for (error in listOf(
            PlatformError.INVALID_REQUEST,
            PlatformError.INVALID_TOKEN,
            PlatformError.TOPOLOGY_SCOPE_DENIED,
            PlatformError.MFA_REQUIRED
        )) {
            val service = StubService()
            service.failure = AuthorizationService.AccessDeniedException(error)
            val response = InstitutionController(service).list(DUMMY_AUTH, CORRELATION, TRACE, "support review", 1, null)
            assertProblem(response.body(), error)
            assertEquals(error.status().code, response.code())
            assertEquals(
                if (error == PlatformError.INVALID_REQUEST || error == PlatformError.INVALID_TOKEN) {
                    emptyList()
                } else {
                    listOf("topology.institution.list")
                },
                service.denials
            )
        }
    }

    @Test
    fun mapsCreateDenialsAndAuditsOnlyAuthenticatedDenials() {
        for (error in listOf(
            PlatformError.INVALID_REQUEST,
            PlatformError.INVALID_TOKEN,
            PlatformError.TOPOLOGY_SCOPE_DENIED,
            PlatformError.MFA_REQUIRED
        )) {
            val service = StubService()
            service.failure = AuthorizationService.AccessDeniedException(error)
            val response = InstitutionController(service).create(
                DUMMY_AUTH,
                "synthetic-key",
                CORRELATION,
                TRACE,
                COMMAND
            )
            assertProblem(response.body(), error)
            assertEquals(error.status().code, response.code())
            assertEquals(
                if (error == PlatformError.INVALID_REQUEST || error == PlatformError.INVALID_TOKEN) {
                    emptyList()
                } else {
                    listOf("topology.institution.create")
                },
                service.denials
            )
        }
    }

    @Test
    fun mapsInvalidRequestsAndIdempotencyConflicts() {
        val service = StubService()
        val controller = InstitutionController(service)
        service.failure = InstitutionService.InvalidRequestException(PlatformError.INVALID_CURSOR)
        assertProblem(
            controller.list(DUMMY_AUTH, CORRELATION, TRACE, "support", 1, "invalid").body(),
            PlatformError.INVALID_CURSOR
        )
        service.failure = InstitutionService.InvalidRequestException(PlatformError.IDEMPOTENCY_KEY_INVALID)
        assertProblem(
            controller.create(DUMMY_AUTH, "short", CORRELATION, TRACE, COMMAND).body(),
            PlatformError.IDEMPOTENCY_KEY_INVALID
        )
        service.failure = InstitutionService.ConflictException(PlatformError.IDEMPOTENCY_CONFLICT)
        val conflict = controller.create(DUMMY_AUTH, "synthetic-key", CORRELATION, TRACE, COMMAND)
        assertEquals(409, conflict.code())
        assertProblem(conflict.body(), PlatformError.IDEMPOTENCY_CONFLICT)
    }

    private class StubService : InstitutionService(
        AuditJdbcFixture().dataSource(),
        ObjectMapper(),
        AuthorizationService(AuditJdbcFixture().dataSource(), "synthetic")
    ) {
        val institution = Institution(UUID.randomUUID(), "Synthetic", "UNIVERSITY", null, true)
        val page = InstitutionPage(listOf(institution), 25, null, false)
        val denials = ArrayList<String>()
        var failure: RuntimeException? = null
        var limit: Int = 0
        var cursor: String? = null

        override fun list(
            authentication: Authentication,
            requestedLimit: Int,
            cursor: String?,
            reason: String?,
            correlationId: UUID,
            traceparent: String?
        ): InstitutionPage {
            failure?.let { throw it }
            limit = requestedLimit
            this.cursor = cursor
            return page
        }

        override fun create(
            authentication: Authentication,
            command: InstitutionCommand?,
            idempotencyKey: String?,
            correlationId: UUID,
            causationId: UUID,
            traceparent: String?
        ): CreateResult {
            failure?.let { throw it }
            return CreateResult(institution, false)
        }

        override fun recordDenied(
            authentication: Authentication,
            action: String,
            reason: String?,
            correlationId: UUID,
            traceparent: String?
        ) {
            denials.add(action)
            assertEquals("support review", reason)
            assertEquals(UUID.fromString(CORRELATION), correlationId)
            assertEquals(TRACE, traceparent)
        }
    }

    companion object {
        private const val CORRELATION = "00000000-0000-0000-0000-000000000010"
        private const val TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        private val DUMMY_AUTH = Authentication.build("synthetic", emptyList(), emptyMap())
        private val COMMAND = InstitutionCommand("Synthetic university", "UNIVERSITY", null, "support review", "MFA_RECENT")

        private fun assertProblem(body: Any?, error: PlatformError) {
            val problem = body as ProblemDetails
            assertEquals(error.definition().code(), problem.code())
            assertEquals(UUID.fromString(CORRELATION), problem.correlationId())
        }
    }
}
