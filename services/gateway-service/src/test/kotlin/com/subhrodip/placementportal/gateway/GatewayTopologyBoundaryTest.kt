package com.subhrodip.placementportal.gateway

import com.subhrodip.placementportal.errors.ProblemDetails
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

internal class GatewayTopologyBoundaryTest {
    @Test
    fun rejectsMissingTenantBeforeAnyDownstreamCall() {
        val probe = clientProbe()
        val controller = TopologyGatewayController(probe.client)

        assertProblem(controller.listCampuses(request(), null, 25, null), "TENANT_CONTEXT_REQUIRED", 400)
        assertProblem(controller.listDepartments(request(), null, 25, null), "TENANT_CONTEXT_REQUIRED", 400)
        assertProblem(controller.listRelationships(request(), null, 25, null), "TENANT_CONTEXT_REQUIRED", 400)

        assertEquals(0, probe.calls.get())
    }

    @Test
    fun rejectsOutOfRangeLimitsBeforeAnyDownstreamCall() {
        val probe = clientProbe()
        val controller = TopologyGatewayController(probe.client)

        assertProblem(controller.listInstitutions(request(), 0, null), "PAGINATION_INVALID", 422)
        assertProblem(controller.listInstitutions(request(), 101, null), "PAGINATION_INVALID", 422)
        assertProblem(controller.listCampuses(request(), INSTITUTION_ID, 0, null), "PAGINATION_INVALID", 422)
        assertProblem(controller.listDepartments(request(), INSTITUTION_ID, 101, null), "PAGINATION_INVALID", 422)
        assertProblem(controller.listRelationships(request(), INSTITUTION_ID, 0, null), "PAGINATION_INVALID", 422)

        assertEquals(0, probe.calls.get())
    }

    @Test
    fun forwardsGovernedCollectionBoundaries() {
        val probe = clientProbe()
        val controller = TopologyGatewayController(probe.client)

        assertEquals(200, controller.listInstitutions(request(), 1, null).status.code)
        assertEquals(200, controller.listCampuses(request(), INSTITUTION_ID, 100, null).status.code)
        assertEquals(200, controller.listDepartments(request(), INSTITUTION_ID, 1, null).status.code)
        assertEquals(200, controller.listRelationships(request(), INSTITUTION_ID, 100, null).status.code)

        assertEquals(4, probe.calls.get())
    }

    @Test
    fun rejectsNullCommandsAsMalformedRequestsBeforeAnyDownstreamCall() {
        val probe = clientProbe()
        val controller = TopologyGatewayController(probe.client)

        assertProblem(controller.createInstitution(request(), "synthetic-key", null), "MALFORMED_REQUEST", 400)
        assertProblem(controller.createCampus(request(), "synthetic-key", null), "MALFORMED_REQUEST", 400)
        assertProblem(controller.createDepartment(request(), "synthetic-key", null), "MALFORMED_REQUEST", 400)
        assertProblem(controller.createRelationship(request(), "synthetic-key", null), "MALFORMED_REQUEST", 400)

        assertEquals(0, probe.calls.get())
    }

    private data class ClientProbe(val client: PlatformAccessClient, val calls: AtomicInteger)

    companion object {
        private val INSTITUTION_ID = UUID.fromString("00000000-0000-0000-0000-000000000001")

        private fun request(): HttpRequest<*> = HttpRequest.GET<Any>("/api/v1/topology")
            .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000002")

        private fun assertProblem(response: HttpResponse<*>, errorName: String, status: Int) {
            assertEquals(status, response.status.code)
            val problem = response.getBody(ProblemDetails::class.java).orElseThrow()
            assertEquals(errorName, problem.errorName())
            assertEquals("application/problem+json", response.contentType.orElseThrow().toString())
        }

        private fun clientProbe(): ClientProbe {
            val calls = AtomicInteger()
            val client = Proxy.newProxyInstance(
                PlatformAccessClient::class.java.classLoader,
                arrayOf(PlatformAccessClient::class.java)
            ) { _, _, _ ->
                calls.incrementAndGet()
                HttpResponse.ok<Any>()
            } as PlatformAccessClient
            return ClientProbe(client, calls)
        }
    }
}
