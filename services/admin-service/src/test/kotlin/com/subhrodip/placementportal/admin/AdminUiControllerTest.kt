package com.subhrodip.placementportal.admin

import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpStatus
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.token.jwt.generator.JwtTokenGenerator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant

class AdminUiControllerTest {
    @Test
    fun missingStaticAssetFailsClosed() {
        val controller = AdminUiController()

        assertEquals(HttpStatus.NOT_FOUND, controller.assetResponse("/static/missing.js", "application/javascript").status)
    }

    @Test
    fun servesUiRoutesAndAllowsControlPlaneScopeWithoutInstitutionId() {
        ApplicationContext.run(
            EmbeddedServer::class.java,
            mapOf(
                "micronaut.server.port" to -1,
                "micronaut.security.enabled" to true,
                "datasources.default.url" to "jdbc:postgresql://127.0.0.1:65535/unavailable",
                "datasources.default.username" to "synthetic-ui-test",
                "datasources.default.password" to "synthetic-ui-test",
                "micronaut.security.token.jwt.claims-validators.issuer" to "https://synthetic.example.test",
                "micronaut.security.token.jwt.claims-validators.audience" to "admin-service",
                "micronaut.security.token.jwt.signatures.jwks.keycloak.url" to "http://127.0.0.1:65535/disabled",
                "micronaut.security.token.jwt.signatures.secret.generator.secret" to "synthetic-test-signing-key-with-at-least-32-bytes",
                "placementportal.security.mfa-assurance-source" to "authenticator-backed",
                "placementportal.telemetry.otlp-endpoint" to "http://localhost:4317",
            ),
        ).use { server ->
            val token = server.applicationContext.getBean(JwtTokenGenerator::class.java)
                .generateToken(
                    mapOf(
                        "sub" to "provider",
                        "iss" to "https://synthetic.example.test",
                        "aud" to "admin-service",
                        "roles" to listOf("platform-super-admin"),
                        "mfa_assurance" to "MFA_RECENT",
                        "mfa_assurance_source" to "authenticator-backed",
                        "exp" to Instant.now().plusSeconds(300).epochSecond,
                    ),
                )
                .orElseThrow()

            HttpClient.newHttpClient().use { client ->
                val deepLink = client.send(
                    HttpRequest.newBuilder(server.uri.resolve("/admin/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(200, deepLink.statusCode())
                assertTrue(deepLink.body().contains("<main id=\"app\">"))

                val missingNestedJs = client.send(
                    HttpRequest.newBuilder(server.uri.resolve("/admin/foo.js")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(404, missingNestedJs.statusCode())

                val traversalJs = client.send(
                    HttpRequest.newBuilder(server.uri.resolve("/..%2Fsecret.js")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(404, traversalJs.statusCode())

                val scope = client.send(
                    HttpRequest.newBuilder(server.uri.resolve("/api/v1/admin/control-plane/scope"))
                        .header("Authorization", "Bearer $token")
                        .GET()
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(200, scope.statusCode())
                assertEquals("""{"scope":"GLOBAL_PROVIDER"}""", scope.body())
            }
        }
    }
}
