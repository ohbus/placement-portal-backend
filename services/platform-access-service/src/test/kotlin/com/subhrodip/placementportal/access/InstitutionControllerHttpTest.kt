package com.subhrodip.placementportal.access

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.ApplicationContext
import io.micronaut.http.HttpStatus
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.token.jwt.generator.JwtTokenGenerator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

internal class InstitutionControllerHttpTest {
    @Test
    fun missingAccessReasonSerializesProblemDetailsAs422ReasonRequired() {
        val dataSource = AuditJdbcFixture().dataSource()
        val stubService = object : InstitutionService(
            dataSource,
            ObjectMapper(),
            AuthorizationService(dataSource, "synthetic-test-only"),
        ) {
            override fun list(
                authentication: Authentication,
                requestedLimit: Int,
                cursor: String?,
                reason: String?,
                correlationId: UUID,
                traceparent: String?,
            ): InstitutionPage {
                AccessReasonValidator.requireValid(reason)
                return InstitutionPage(emptyList(), requestedLimit, null, false)
            }

            override fun recordDenied(
                authentication: Authentication,
                action: String,
                reason: String?,
                correlationId: UUID,
                traceparent: String?,
            ) {
                // No-op in HTTP serialization test
            }
        }

        val context = ApplicationContext.builder(
            mapOf(
                "micronaut.server.port" to -1,
                "datasources.default.enabled" to false,
                "flyway.datasources.default.enabled" to false,
                "kafka.enabled" to false,
                "placementportal.outbox.poll-interval" to "24h",
                "micronaut.security.token.jwt.claims-validators.issuer" to "https://synthetic.example.test",
                "micronaut.security.token.jwt.claims-validators.audience" to "platform-access-service",
                "micronaut.security.token.jwt.signatures.secret.generator.secret" to
                    "synthetic-platform-access-signing-key-with-at-least-thirty-two-bytes",
                "micronaut.security.token.jwt.signatures.jwks.keycloak.url" to "http://127.0.0.1:65535/disabled",
                "MFA_ASSURANCE_SOURCE" to "synthetic-test-only",
                "KAFKA_BOOTSTRAP_SERVERS" to "127.0.0.1:9092",
                "OTEL_EXPORTER_OTLP_ENDPOINT" to "http://127.0.0.1:4318",
                "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_ISSUER" to "https://synthetic.example.test",
                "MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_AUDIENCE" to "platform-access-service",
                "MICRONAUT_SECURITY_TOKEN_JWT_SIGNATURES_JWKS_KEYCLOAK_URL" to "http://127.0.0.1:65535/disabled",
                "DATASOURCES_DEFAULT_URL" to "jdbc:postgresql://127.0.0.1:5432/synthetic",
                "DATASOURCES_DEFAULT_USERNAME" to "synthetic",
                "DATASOURCES_DEFAULT_PASSWORD" to "synthetic",
            ),
        ).build()
        context.registerSingleton(DataSource::class.java, dataSource)
        context.registerSingleton(InstitutionService::class.java, stubService)
        context.start()
        val server = context.getBean(EmbeddedServer::class.java).start()
        try {
            val token = context.getBean(JwtTokenGenerator::class.java).generateToken(
                mapOf(
                    "iss" to "https://synthetic.example.test",
                    "sub" to "synthetic-super-admin",
                    "aud" to "platform-access-service",
                    "exp" to Instant.now().plusSeconds(120).epochSecond,
                    "roles" to listOf("platform-super-admin"),
                    "mfa_assurance" to "MFA_RECENT",
                    "mfa_assurance_source" to "synthetic-test-only",
                ),
            ).orElseThrow()

            val client = HttpClient.newHttpClient()
            val request = HttpRequest.newBuilder()
                .uri(server.uri.resolve("/api/v1/topology/institutions"))
                .header("Authorization", "Bearer $token")
                .header("X-Correlation-Id", UUID.randomUUID().toString())
                .header("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")
                .GET()
                .build()

            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            assertEquals(HttpStatus.UNPROCESSABLE_ENTITY.code, response.statusCode())
            val contentType = response.headers().firstValue("Content-Type").orElse("")
            assertTrue(
                contentType.startsWith("application/problem+json"),
                "Expected application/problem+json, got $contentType",
            )
            val json = ObjectMapper().readTree(response.body())
            assertEquals("REASON_REQUIRED", json.path("errorName").asText())
            assertEquals(422, json.path("status").asInt())
        } finally {
            server.stop()
            context.stop()
        }
    }
}
