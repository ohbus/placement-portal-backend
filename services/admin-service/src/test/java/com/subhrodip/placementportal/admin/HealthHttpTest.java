package com.subhrodip.placementportal.admin;

import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HealthHttpTest {
    @Test
    void healthIsAnonymousWhileControlPlaneRemainsProtected() throws Exception {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of(
                "micronaut.server.port", -1, "micronaut.security.enabled", true,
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
            HttpResponse<String> deepLink = client.send(
                    HttpRequest.newBuilder(server.getURI().resolve("/admin/dashboards/overview")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, deepLink.statusCode());
            assertEquals(index.body(), deepLink.body());
            HttpResponse<String> asset = client.send(
                    HttpRequest.newBuilder(server.getURI().resolve("/admin.js")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, asset.statusCode());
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
