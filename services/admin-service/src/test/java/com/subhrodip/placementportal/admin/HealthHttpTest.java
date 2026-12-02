package com.subhrodip.placementportal.admin;

import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HealthHttpTest {
    @Test
    void healthIsAnonymousWhileControlPlaneRemainsProtected() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of(
                "micronaut.server.port", -1, "micronaut.security.enabled", true,
                "datasources.default.url", "jdbc:postgresql://127.0.0.1:65535/unavailable",
                "datasources.default.username", "synthetic-health-test",
                "datasources.default.password", "synthetic-health-test",
                "micronaut.security.token.jwt.claims-validators.issuer", "https://synthetic.example.test",
                "micronaut.security.token.jwt.claims-validators.audience", "admin-service",
                "micronaut.security.token.jwt.signatures.jwks.keycloak.url", "http://127.0.0.1:65535/disabled",
                "placementportal.telemetry.otlp-endpoint", "http://localhost:4317"));
             HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> health = client.send(
                    HttpRequest.newBuilder(server.getURI().resolve("/api/v1/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
            assertEquals("{\"status\":\"UP\"}", health.body());
            HttpResponse<String> index = client.send(
                    HttpRequest.newBuilder(server.getURI().resolve("/")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, index.statusCode());
            assertEquals("text/html", index.headers().firstValue("content-type").orElse("").split(";")[0]);
            // The fallback is a real provider-control surface, so keep its basic accessibility and scope boundary executable.
            assertTrue(index.body().contains("<main id=\"app\">")
                    && index.body().contains("aria-label=\"Provider controls\""));
            assertFalse(index.body().matches("(?is).*\\b(applicant|student|faculty|academic)\\b.*"));
            HttpResponse<String> deepLink = client.send(
                    HttpRequest.newBuilder(server.getURI().resolve("/admin/dashboards/overview")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, deepLink.statusCode());
            assertEquals(index.body(), deepLink.body());
            HttpResponse<String> asset = client.send(
                    HttpRequest.newBuilder(server.getURI().resolve("/admin.js")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, asset.statusCode());
            assertFalse(asset.body().matches("(?is).*(email|phone|password|token|secret|document[-_ ]?(bytes|content)).*"));
            HttpResponse<String> stylesheet = client.send(
                    HttpRequest.newBuilder(server.getURI().resolve("/admin.css")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, stylesheet.statusCode());
            HttpResponse<String> missingAsset = client.send(
                    HttpRequest.newBuilder(server.getURI().resolve("/admin/missing.js")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(404, missingAsset.statusCode());
            HttpResponse<String> controlPlane = client.send(
                    HttpRequest.newBuilder(server.getURI().resolve("/api/v1/admin/control-plane/health"))
                            .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(401, controlPlane.statusCode());
        }
    }
}
