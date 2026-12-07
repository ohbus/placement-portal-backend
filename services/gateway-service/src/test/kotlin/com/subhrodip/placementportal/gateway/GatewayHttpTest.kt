package com.subhrodip.placementportal.gateway

import com.nimbusds.jose.JOSEException
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import io.micronaut.context.annotation.Property
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Date

@MicronautTest
@Property(
    name = "micronaut.security.token.jwt.claims-validators.issuer",
    value = "https://issuer.example/realms/placement-portal"
)
@Property(name = "micronaut.security.token.jwt.claims-validators.audience", value = "placement-portal-api")
@Property(name = "micronaut.security.token.jwt.claims-validators.expiration", value = "true")
@Property(name = "micronaut.security.token.jwt.claims-validators.not-before", value = "true")
@Property(name = "PLATFORM_ACCESS_URL", value = "http://127.0.0.1:65535")
@Property(name = "placementportal.telemetry.otlp-endpoint", value = "")
@Property(
    name = "micronaut.security.token.jwt.signatures.jwks.keycloak.url",
    value = "http://127.0.0.1:65535/test-only-disabled"
)
@Property(
    name = "micronaut.security.token.jwt.signatures.secret.test.secret",
    value = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
)
@Property(name = "micronaut.security.token.jwt.signatures.secret.test.jws-algorithm", value = "HS256")
class GatewayHttpTest {
    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Test
    fun healthIsAnonymous() {
        assertEquals(200, client.toBlocking().exchange<Any, Any>(HttpRequest.GET("/api/v1/health")).status.code)
    }

    @Test
    fun operationalEndpointsRemainAnonymousAndReadinessFailsClosed() {
        assertEquals(200, client.toBlocking().exchange<Any, Any>(HttpRequest.GET("/api/v1/liveness")).status.code)
        assertEquals(200, client.toBlocking().exchange<Any, Any>(HttpRequest.GET("/api/v1/metrics")).status.code)
        assertEquals(200, client.toBlocking().exchange<Any, Any>(HttpRequest.GET("/prometheus")).status.code)

        val readiness = assertThrows(HttpClientResponseException::class.java) {
            client.toBlocking().exchange<Any, Any>(HttpRequest.GET("/api/v1/readiness"))
        }
        assertEquals(503, readiness.status.code)
    }

    @Test
    fun unsupportedApiVersionIsAnRfcProblem() {
        val correlationId = "00000000-0000-0000-0000-000000000001"
        val failure = assertThrows(HttpClientResponseException::class.java) {
            client.toBlocking().exchange<Any, Any>(
                HttpRequest.GET<Any>("/api/v2/health").header("X-Correlation-Id", correlationId)
            )
        }

        assertEquals(404, failure.status.code)
        assertEquals("application/problem+json", failure.response.contentType.orElseThrow().toString())
        val problem = failure.response.getBody(String::class.java).orElseThrow()
        assertTrue(problem.contains("API_VERSION_UNSUPPORTED"), problem)
        assertTrue(problem.contains(correlationId), problem)
    }

    @Test
    fun invalidBearerTokenIsAnRfcProblem() {
        val failure = assertThrows(HttpClientResponseException::class.java) {
            client.toBlocking().exchange<Any, Any>(
                HttpRequest.GET<Any>("/api/v1/topology/institutions").bearerAuth("not.a.jwt")
            )
        }

        assertEquals(401, failure.status.code)
        assertEquals("application/problem+json", failure.response.contentType.orElseThrow().toString())
        val problem = failure.response.getBody(String::class.java).orElseThrow()
        assertTrue(problem.contains("INVALID_TOKEN"), problem)
        assertTrue(problem.contains("requestId"), problem)
    }

    @Test
    @Throws(JOSEException::class)
    fun expiredBearerTokenIsAnRfcProblem() {
        assertInvalidToken(token(Instant.now().minusSeconds(1)))
    }

    @Test
    @Throws(JOSEException::class)
    fun wrongIssuerBearerTokenIsAnRfcProblem() {
        assertInvalidToken(token("https://unexpected.example/realms/other", Instant.now().plusSeconds(60)))
    }

    @Test
    @Throws(JOSEException::class)
    fun validSignedTokenReachesDependencyBoundary() {
        val correlationId = "00000000-0000-0000-0000-000000000001"
        val traceparent = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01"
        val failure = assertThrows(HttpClientResponseException::class.java) {
            client.toBlocking().exchange<Any, Any>(
                HttpRequest.GET<Any>("/api/v1/topology/institutions")
                    .header("X-Correlation-Id", correlationId)
                    .header("traceparent", traceparent)
                    .header("X-Access-Reason", "synthetic test")
                    .bearerAuth(token(Instant.now().plusSeconds(60)))
            )
        }

        assertEquals(503, failure.status.code)
        assertEquals("application/problem+json", failure.response.contentType.orElseThrow().toString())
        assertEquals(correlationId, failure.response.headers["X-Correlation-Id"])
        assertEquals(traceparent, failure.response.headers["traceparent"])
        assertTrue(failure.response.getBody(String::class.java).orElseThrow().contains("DEPENDENCY_UNAVAILABLE"))
    }

    @Test
    @Throws(JOSEException::class)
    fun missingTenantContextIsGovernedProblem() {
        val correlationId = "00000000-0000-0000-0000-000000000001"
        val failure = assertThrows(HttpClientResponseException::class.java) {
            client.toBlocking().exchange<Any, Any>(
                HttpRequest.GET<Any>("/api/v1/topology/campuses")
                    .header("X-Correlation-Id", correlationId)
                    .header("X-Access-Reason", "synthetic test")
                    .bearerAuth(token(Instant.now().plusSeconds(60)))
            )
        }

        assertEquals(400, failure.status.code)
        assertEquals("application/problem+json", failure.response.contentType.orElseThrow().toString())
        val problem = failure.response.getBody(String::class.java).orElseThrow()
        assertTrue(problem.contains("TENANT_CONTEXT_REQUIRED"), problem)
        assertTrue(problem.contains(correlationId), problem)
    }

    @Test
    @Throws(JOSEException::class)
    fun authenticatedPrincipalsFromSameIpHaveIsolatedRateLimitBuckets() {
        val principalAToken = token(TEST_ISSUER, Instant.now().plusSeconds(60), "rate-limit-principal-a")
        val principalBToken = token(TEST_ISSUER, Instant.now().plusSeconds(60), "rate-limit-principal-b")

        repeat(120) {
            val failure = assertThrows(HttpClientResponseException::class.java) {
                client.toBlocking().exchange<Any, Any>(
                    HttpRequest.GET<Any>("/api/v1/topology/campuses").bearerAuth(principalAToken)
                )
            }
            assertEquals(400, failure.status.code)
        }

        val limited = assertThrows(HttpClientResponseException::class.java) {
            client.toBlocking().exchange<Any, Any>(
                HttpRequest.GET<Any>("/api/v1/topology/campuses").bearerAuth(principalAToken)
            )
        }
        assertEquals(429, limited.status.code)
        assertTrue(limited.response.getBody(String::class.java).orElseThrow().contains("RATE_LIMIT_EXCEEDED"))

        val principalBResponse = assertThrows(HttpClientResponseException::class.java) {
            client.toBlocking().exchange<Any, Any>(
                HttpRequest.GET<Any>("/api/v1/topology/campuses").bearerAuth(principalBToken)
            )
        }
        assertEquals(400, principalBResponse.status.code)
    }

    private fun assertInvalidToken(token: String) {
        val failure = assertThrows(HttpClientResponseException::class.java) {
            client.toBlocking().exchange<Any, Any>(
                HttpRequest.GET<Any>("/api/v1/topology/institutions").bearerAuth(token)
            )
        }

        assertEquals(401, failure.status.code)
        assertEquals("application/problem+json", failure.response.contentType.orElseThrow().toString())
        assertTrue(failure.response.getBody(String::class.java).orElseThrow().contains("INVALID_TOKEN"))
    }

    companion object {
        private const val TEST_SECRET =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        private const val TEST_ISSUER = "https://issuer.example/realms/placement-portal"
        private const val TEST_AUDIENCE = "placement-portal-api"

        @Throws(JOSEException::class)
        private fun token(expiration: Instant): String = token(TEST_ISSUER, expiration)

        @Throws(JOSEException::class)
        private fun token(issuer: String, expiration: Instant, subject: String = "gateway-test-subject"): String {
            val claims = JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject(subject)
                .audience(TEST_AUDIENCE)
                .issueTime(Date.from(Instant.now()))
                .notBeforeTime(Date.from(Instant.now().minusSeconds(1)))
                .expirationTime(Date.from(expiration))
                .build()
            val signedJwt = SignedJWT(JWSHeader(JWSAlgorithm.HS256), claims)
            signedJwt.sign(MACSigner(TEST_SECRET))
            return signedJwt.serialize()
        }
    }
}
