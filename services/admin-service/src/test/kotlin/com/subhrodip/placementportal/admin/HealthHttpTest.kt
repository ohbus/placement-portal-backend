package com.subhrodip.placementportal.admin

import io.micronaut.context.ApplicationContext
import io.micronaut.runtime.server.EmbeddedServer
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HealthHttpTest {
    @Test
    fun healthIsAnonymousWhileControlPlaneRemainsProtected() {
        ApplicationContext.run(
            EmbeddedServer::class.java,
            mapOf(
                "micronaut.server.port" to -1,
                "micronaut.security.enabled" to true,
                "datasources.default.url" to "jdbc:postgresql://127.0.0.1:65535/unavailable",
                "datasources.default.username" to "synthetic-health-test",
                "datasources.default.password" to "synthetic-health-test",
                "micronaut.security.token.jwt.claims-validators.issuer" to "https://synthetic.example.test",
                "micronaut.security.token.jwt.claims-validators.audience" to "admin-service",
                "micronaut.security.token.jwt.signatures.jwks.keycloak.url" to "http://127.0.0.1:65535/disabled",
                "placementportal.telemetry.otlp-endpoint" to "http://localhost:4317",
            ),
        ).use { server ->
            HttpClient.newHttpClient().use { client ->
                val health = client.send(
                    HttpRequest.newBuilder(server.uri.resolve("/api/v1/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(200, health.statusCode())
                assertEquals("{\"status\":\"UP\"}", health.body())
                val index = client.send(
                    HttpRequest.newBuilder(server.uri.resolve("/")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(200, index.statusCode())
                assertEquals("text/html", index.headers().firstValue("content-type").orElse("").split(";")[0])
                assertTrue(index.body().contains("<main id=\"app\">") && index.body().contains("aria-label=\"Provider controls\""))
                assertFalse(index.body().matches(Regex("(?is).*(applicant|student|faculty|academic).*")))
                val deepLink = client.send(
                    HttpRequest.newBuilder(server.uri.resolve("/admin/dashboards/overview")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(200, deepLink.statusCode())
                assertEquals(index.body(), deepLink.body())
                val asset = client.send(
                    HttpRequest.newBuilder(server.uri.resolve("/admin.js")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(200, asset.statusCode())
                assertFalse(asset.body().matches(Regex("(?is).*(email|phone|password|token|secret|document[-_ ]?(bytes|content)).*")))
                val stylesheet = client.send(
                    HttpRequest.newBuilder(server.uri.resolve("/admin.css")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(200, stylesheet.statusCode())
                val missingAsset = client.send(
                    HttpRequest.newBuilder(server.uri.resolve("/admin/missing.js")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(404, missingAsset.statusCode())
                val controlPlane = client.send(
                    HttpRequest.newBuilder(server.uri.resolve("/api/v1/admin/control-plane/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(401, controlPlane.statusCode())
            }
        }
    }
}
