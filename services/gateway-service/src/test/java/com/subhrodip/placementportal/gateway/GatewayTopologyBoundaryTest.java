package com.subhrodip.placementportal.gateway;

import com.subhrodip.placementportal.errors.ProblemDetails;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GatewayTopologyBoundaryTest {
    private static final UUID INSTITUTION_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void rejectsMissingTenantBeforeAnyDownstreamCall() {
        ClientProbe probe = clientProbe();
        TopologyGatewayController controller = new TopologyGatewayController(probe.client());

        assertProblem(controller.listCampuses(request(), null, 25, null), "TENANT_CONTEXT_REQUIRED", 400);
        assertProblem(controller.listDepartments(request(), null, 25, null), "TENANT_CONTEXT_REQUIRED", 400);
        assertProblem(controller.listRelationships(request(), null, 25, null), "TENANT_CONTEXT_REQUIRED", 400);

        assertEquals(0, probe.calls().get());
    }

    @Test
    void rejectsOutOfRangeLimitsBeforeAnyDownstreamCall() {
        ClientProbe probe = clientProbe();
        TopologyGatewayController controller = new TopologyGatewayController(probe.client());

        assertProblem(controller.listInstitutions(request(), 0, null), "PAGINATION_INVALID", 422);
        assertProblem(controller.listInstitutions(request(), 101, null), "PAGINATION_INVALID", 422);
        assertProblem(controller.listCampuses(request(), INSTITUTION_ID, 0, null), "PAGINATION_INVALID", 422);
        assertProblem(controller.listDepartments(request(), INSTITUTION_ID, 101, null), "PAGINATION_INVALID", 422);
        assertProblem(controller.listRelationships(request(), INSTITUTION_ID, 0, null), "PAGINATION_INVALID", 422);

        assertEquals(0, probe.calls().get());
    }

    @Test
    void forwardsGovernedCollectionBoundaries() {
        ClientProbe probe = clientProbe();
        TopologyGatewayController controller = new TopologyGatewayController(probe.client());

        assertEquals(200, controller.listInstitutions(request(), 1, null).getStatus().getCode());
        assertEquals(200, controller.listCampuses(request(), INSTITUTION_ID, 100, null).getStatus().getCode());
        assertEquals(200, controller.listDepartments(request(), INSTITUTION_ID, 1, null).getStatus().getCode());
        assertEquals(200, controller.listRelationships(request(), INSTITUTION_ID, 100, null).getStatus().getCode());

        assertEquals(4, probe.calls().get());
    }

    @Test
    void rejectsNullCommandsAsMalformedRequestsBeforeAnyDownstreamCall() {
        ClientProbe probe = clientProbe();
        TopologyGatewayController controller = new TopologyGatewayController(probe.client());

        assertProblem(controller.createInstitution(request(), "synthetic-key", null), "MALFORMED_REQUEST", 400);
        assertProblem(controller.createCampus(request(), "synthetic-key", null), "MALFORMED_REQUEST", 400);
        assertProblem(controller.createDepartment(request(), "synthetic-key", null), "MALFORMED_REQUEST", 400);
        assertProblem(controller.createRelationship(request(), "synthetic-key", null), "MALFORMED_REQUEST", 400);

        assertEquals(0, probe.calls().get());
    }

    private static HttpRequest<?> request() {
        return HttpRequest.GET("/api/v1/topology")
                .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000002");
    }

    private static void assertProblem(HttpResponse<?> response, String errorName, int status) {
        assertEquals(status, response.getStatus().getCode());
        ProblemDetails problem = response.getBody(ProblemDetails.class).orElseThrow();
        assertEquals(errorName, problem.errorName());
        assertEquals("application/problem+json", response.getContentType().orElseThrow().toString());
    }

    private static ClientProbe clientProbe() {
        AtomicInteger calls = new AtomicInteger();
        PlatformAccessClient client = (PlatformAccessClient) Proxy.newProxyInstance(
                PlatformAccessClient.class.getClassLoader(),
                new Class<?>[]{PlatformAccessClient.class},
                (proxy, method, arguments) -> {
                    calls.incrementAndGet();
                    return HttpResponse.ok();
                });
        return new ClientProbe(client, calls);
    }

    private record ClientProbe(PlatformAccessClient client, AtomicInteger calls) {
    }
}
