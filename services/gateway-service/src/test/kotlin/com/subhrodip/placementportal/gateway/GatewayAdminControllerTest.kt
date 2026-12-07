package com.subhrodip.placementportal.gateway

import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

internal class GatewayAdminControllerTest {
    @Test
    fun forwardsAuditHeadersAndFilters() {
        val auditCorrelationId = UUID.randomUUID()
        val institutionId = UUID.randomUUID()
        val expected = AuditPage(emptyList(), 25, null, false)
        val arguments = AtomicReference<Array<Any?>>()
        val client = Proxy.newProxyInstance(
            PlatformAccessClient::class.java.classLoader,
            arrayOf(PlatformAccessClient::class.java)
        ) { _, method, methodArguments ->
            if (method.name == "searchAudit") {
                arguments.set(methodArguments)
                HttpResponse.ok(expected)
            } else {
                null
            }
        } as PlatformAccessClient

        val response = AdminGatewayController(client).searchAudit(
            HttpRequest.GET<Any>("/api/v1/admin/audit")
                .bearerAuth("synthetic-token")
                .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000001")
                .header("traceparent", "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01"),
            25,
            "cursor",
            "2026-01-01T00:00:00Z",
            "2026-01-02T00:00:00Z",
            "issuer",
            "subject",
            "topology.create",
            "SUCCESS",
            auditCorrelationId,
            "00-abcdefabcdefabcdefabcdefabcdefab-fedcfedcfedcfedc-01",
            institutionId,
            "GLOBAL_PROVIDER",
            "audit review"
        )

        assertEquals(expected, response.body())
        assertArrayEquals(
            arrayOf<Any?>(
                "Bearer synthetic-token",
                "00000000-0000-0000-0000-000000000001",
                "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01",
                "audit review",
                25,
                "cursor",
                "2026-01-01T00:00:00Z",
                "2026-01-02T00:00:00Z",
                "issuer",
                "subject",
                "topology.create",
                "SUCCESS",
                auditCorrelationId,
                "00-abcdefabcdefabcdefabcdefabcdefab-fedcfedcfedcfedc-01",
                institutionId,
                "GLOBAL_PROVIDER"
            ),
            arguments.get()
        )
    }
}
