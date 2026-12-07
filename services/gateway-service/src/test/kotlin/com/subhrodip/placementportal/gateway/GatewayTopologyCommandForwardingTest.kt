package com.subhrodip.placementportal.gateway

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

internal class GatewayTopologyCommandForwardingTest {
    @Test
    fun forwardsAllValidTopologyCommandsAndOpenEndedQueries() {
        val calls = AtomicInteger()
        val client = Proxy.newProxyInstance(
            PlatformAccessClient::class.java.classLoader,
            arrayOf(PlatformAccessClient::class.java)
        ) { _, _, _ ->
            calls.incrementAndGet()
            HttpResponse.ok<Any>()
        } as PlatformAccessClient
        val controller = TopologyGatewayController(client)
        val request = HttpRequest.GET<Any>("/api/v1/topology")
            .header("Authorization", "Bearer synthetic")
            .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000402")
            .header("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")

        assertEquals(200, controller.listInstitutions(request, null, null).status.code)
        assertEquals(
            200,
            controller.createInstitution(
                request,
                "synthetic-key",
                InstitutionCommand("synthetic-institution", "UNIVERSITY", ID, "synthetic reason", "MFA_RECENT")
            ).status.code
        )
        assertEquals(
            200,
            controller.createCampus(
                request,
                "synthetic-key",
                CampusCommand(ID, "synthetic-campus", true, "synthetic reason", "MFA_RECENT")
            ).status.code
        )
        assertEquals(
            200,
            controller.createDepartment(
                request,
                "synthetic-key",
                DepartmentCommand(ID, ID, "synthetic-department", true, "synthetic reason", "MFA_RECENT")
            ).status.code
        )
        assertEquals(
            200,
            controller.createRelationship(
                request,
                "synthetic-key",
                RelationshipCommand(ID, ID, "AFFILIATED", true, "synthetic reason", "MFA_RECENT")
            ).status.code
        )

        assertEquals(5, calls.get())
    }

    companion object {
        private val ID = UUID.fromString("00000000-0000-0000-0000-000000000401")
    }
}
