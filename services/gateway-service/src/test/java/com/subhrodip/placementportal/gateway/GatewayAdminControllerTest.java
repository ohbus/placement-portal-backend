package com.subhrodip.placementportal.gateway;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class GatewayAdminControllerTest {
    @Test
    void forwardsAuditHeadersAndFilters() {
        UUID auditCorrelationId = UUID.randomUUID();
        UUID institutionId = UUID.randomUUID();
        AuditPage expected = new AuditPage(List.of(), 25, null, false);
        AtomicReference<Object[]> arguments = new AtomicReference<>();
        PlatformAccessClient client = (PlatformAccessClient) Proxy.newProxyInstance(
                PlatformAccessClient.class.getClassLoader(),
                new Class<?>[]{PlatformAccessClient.class},
                (proxy, method, methodArguments) -> {
                    if (method.getName().equals("searchAudit")) {
                        arguments.set(methodArguments);
                        return HttpResponse.ok(expected);
                    }
                    return null;
                });

        HttpResponse<AuditPage> response = new AdminGatewayController(client).searchAudit(
                HttpRequest.GET("/api/v1/admin/audit")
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
                "audit review");

        assertEquals(expected, response.body());
        assertArrayEquals(new Object[]{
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
        }, arguments.get());
    }
}
