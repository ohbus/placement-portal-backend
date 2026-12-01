package com.subhrodip.placementportal.admin;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AdminControlPlaneTest {
    @Test
    void healthRequiresProviderReason() {
        AdminControlPlaneController controller = new AdminControlPlaneController(new AdminAuthorization());
        Authentication authentication = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "recent"));
        assertEquals(HttpStatus.OK, controller.health(HttpRequest.GET("/")
                .header("X-Access-Reason", "synthetic health review"), authentication).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.health(HttpRequest.GET("/"), authentication).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.health(HttpRequest.GET("/"),
                Authentication.build("provider", List.of("student"), Map.of())).getStatus());
    }
    @Test
    void authorizedProviderReceivesControlPlaneResponses() {
        AdminControlPlaneController controller = new AdminControlPlaneController(new AdminAuthorization());
        Authentication provider = Authentication.build("provider", List.of("platform-super-admin"),
                Map.of("mfa_assurance", "recent"));
        HttpRequest<?> request = HttpRequest.GET("/").header("X-Access-Reason", "synthetic review");
        assertEquals(Map.of("issuer", "${KEYCLOAK_ISSUER}", "status", "configured"),
                controller.idp(request, provider).body());
        assertEquals(Map.of("status", "UP", "source", "local-control-plane"),
                controller.health(request, provider).body());
        assertEquals(Map.of("status", "UNKNOWN", "dlq", "operator-check-required"),
                controller.kafka(request, provider).body());
        assertEquals(Map.of("status", "STALE", "scope", "visible-institution"),
                controller.kpis(request, provider).body());
        assertEquals(Map.of("grafanaPath", "/grafana", "scope", "visible-institution"),
                controller.dashboards(request, provider).body());
        UUID institution = UUID.randomUUID();
        assertEquals(Map.of("scope", institution.toString()),
                controller.scope(request, provider, institution).body());
        assertEquals(HttpStatus.FORBIDDEN, controller.scope(request, null, institution).getStatus());
    }

}
