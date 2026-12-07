package com.subhrodip.placementportal.analytics

import com.fasterxml.jackson.databind.ObjectMapper
import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpStatus
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.token.jwt.generator.JwtTokenGenerator
import io.micronaut.test.annotation.MockBean
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.UUID

@MicronautTest(transactional = false)
@Property(name = "flyway.datasources.default.enabled", value = "false")
@Property(name = "datasources.default.enabled", value = "false")
@Property(name = "micronaut.security.token.jwt.claims-validators.issuer", value = "https://synthetic.example.test")
@Property(name = "micronaut.security.token.jwt.claims-validators.audience", value = "analytics-service")
@Property(
    name = "micronaut.security.token.jwt.signatures.secret.generator.secret",
    value = "synthetic-analytics-signing-key-with-at-least-thirty-two-bytes",
)
@Property(name = "placementportal.security.mfa-assurance-source", value = "synthetic-test-only")
internal class AnalyticsControllerHttpTest {
    @Inject
    lateinit var server: EmbeddedServer

    @Inject
    lateinit var tokenGenerator: JwtTokenGenerator

    @MockBean(AnalyticsStore::class)
    fun analyticsStore(): AnalyticsStore = InMemoryAnalyticsStore()

    @Test
    fun enforcesSecuredRoutesStatusMappingAndSerde() {
        val client = HttpClient.newHttpClient()
        val eventId = UUID.randomUUID()
        val payload = JSON.writeValueAsString(
            mapOf(
                "eventId" to eventId,
                "type" to "student.enrolled",
                "institutionId" to INSTITUTION,
                "occurredAt" to Instant.now().toString(),
                "correlationId" to UUID.randomUUID(),
                "data" to emptyMap<String, Any>(),
            ),
        )

        val unauthenticated = send(client, "POST", "/events", payload, null)
        assertEquals(HttpStatus.UNAUTHORIZED.code, unauthenticated.statusCode())

        val operatorToken = token(listOf("institution-operator"), INSTITUTION.toString())
        val accepted = send(client, "POST", "/events", payload, operatorToken)
        assertEquals(HttpStatus.ACCEPTED.code, accepted.statusCode())
        assertEquals("APPLIED", JSON.readTree(accepted.body()).path("outcome").asText())

        val snapshot = send(client, "GET", "/kpis/enrolment-total/$INSTITUTION", null, operatorToken)
        assertEquals(HttpStatus.OK.code, snapshot.statusCode())
        assertEquals(1, JSON.readTree(snapshot.body()).path("value").asInt())

        val foreignToken = token(listOf("institution-operator"), OTHER.toString())
        val foreignRead = send(client, "GET", "/kpis/enrolment-total/$INSTITUTION", null, foreignToken)
        assertTrue(foreignRead.statusCode() >= 400)

        val providerToken = token(listOf("platform-super-admin"), null)
        val rebuildPayload = JSON.writeValueAsString(
            mapOf(
                "institutionId" to INSTITUTION,
                "history" to listOf(JSON.readTree(payload)),
            ),
        )
        val rebuilt = send(client, "POST", "/rebuild", rebuildPayload, providerToken)
        assertEquals(HttpStatus.ACCEPTED.code, rebuilt.statusCode())
        assertEquals("REBUILT", JSON.readTree(rebuilt.body()).path("status").asText())
    }

    private fun token(roles: List<String>, institutionId: String?): String {
        val claims = mutableMapOf<String, Any>(
            "iss" to "https://synthetic.example.test",
            "sub" to "synthetic-actor",
            "aud" to "analytics-service",
            "exp" to Instant.now().plusSeconds(120).epochSecond,
            "roles" to roles,
            "mfa_assurance" to "MFA_RECENT",
            "mfa_assurance_source" to "synthetic-test-only",
        )
        if (institutionId != null) {
            claims["institution_id"] = institutionId
        }
        return tokenGenerator.generateToken(claims).orElseThrow()
    }

    private fun send(
        client: HttpClient,
        method: String,
        path: String,
        payload: String?,
        token: String?,
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(server.uri.resolve("/api/v1/analytics$path"))
            .header("X-Access-Reason", "synthetic http test")
        if (token != null) builder.header("Authorization", "Bearer $token")
        if (payload != null) builder.header("Content-Type", "application/json")
        return client.send(
            builder.method(
                method,
                if (payload == null) HttpRequest.BodyPublishers.noBody()
                else HttpRequest.BodyPublishers.ofString(payload),
            ).build(),
            HttpResponse.BodyHandlers.ofString(),
        )
    }

    private class InMemoryAnalyticsStore : AnalyticsStore {
        private val claimed = mutableSetOf<UUID>()
        private val values = mutableMapOf<String, KpiSnapshot>()

        override fun claim(event: ProjectionEvent): Boolean = claimed.add(event.eventId!!)

        override fun apply(institutionId: UUID, kpiId: String, delta: BigDecimal, event: ProjectionEvent) {
            val key = "$institutionId:$kpiId"
            val current = values[key]?.value ?: BigDecimal.ZERO
            values[key] = KpiSnapshot(kpiId, institutionId, current.add(delta), event.occurredAt, "FRESH", event.eventId)
        }

        override fun read(institutionId: UUID, kpiId: String, now: Instant): KpiSnapshot =
            values["$institutionId:$kpiId"]
                ?: KpiSnapshot(kpiId, institutionId, BigDecimal.ZERO, null, "NEVER", null)

        override fun quarantine(event: ProjectionEvent, reason: String) {
        }

        override fun operation(
            operation: String,
            institutionId: UUID?,
            event: ProjectionEvent?,
            scope: AnalyticsScope,
            outcome: String,
        ) {
        }

        override fun rebuild(institutionId: UUID, effects: List<AnalyticsStore.ProjectionEffect>) {
            values.keys.removeIf { it.startsWith("$institutionId:") }
            for (effect in effects) {
                if (effect.kpiId != null) {
                    apply(institutionId, effect.kpiId, effect.value!!, effect.event)
                }
            }
        }
    }

    private companion object {
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101")
        private val OTHER = UUID.fromString("00000000-0000-0000-0000-000000000102")
        private val JSON = ObjectMapper()
    }
}
