package com.subhrodip.placementportal.gateway;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GatewayTopologyCommandForwardingTest {
    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000401");

    @Test
    void forwardsAllValidTopologyCommandsAndOpenEndedQueries() {
        AtomicInteger calls = new AtomicInteger();
        PlatformAccessClient client = (PlatformAccessClient) Proxy.newProxyInstance(
                PlatformAccessClient.class.getClassLoader(), new Class<?>[]{PlatformAccessClient.class},
                (proxy, method, args) -> {
                    calls.incrementAndGet();
                    return HttpResponse.ok();
                });
        TopologyGatewayController controller = new TopologyGatewayController(client);
        HttpRequest<?> request = HttpRequest.GET("/api/v1/topology")
                .header("Authorization", "Bearer synthetic")
                .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000402")
                .header("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");

        assertEquals(200, controller.listInstitutions(request, null, null).getStatus().getCode());
        assertEquals(200, controller.createInstitution(request, "synthetic-key",
                new InstitutionCommand("synthetic-institution", "UNIVERSITY", ID, "synthetic reason", "MFA_RECENT"))
                .getStatus().getCode());
        assertEquals(200, controller.createCampus(request, "synthetic-key",
                new CampusCommand(ID, "synthetic-campus", true, "synthetic reason", "MFA_RECENT"))
                .getStatus().getCode());
        assertEquals(200, controller.createDepartment(request, "synthetic-key",
                new DepartmentCommand(ID, ID, "synthetic-department", true, "synthetic reason", "MFA_RECENT"))
                .getStatus().getCode());
        assertEquals(200, controller.createRelationship(request, "synthetic-key",
                new RelationshipCommand(ID, ID, "AFFILIATED", true, "synthetic reason", "MFA_RECENT"))
                .getStatus().getCode());

        assertEquals(5, calls.get());
    }
}
