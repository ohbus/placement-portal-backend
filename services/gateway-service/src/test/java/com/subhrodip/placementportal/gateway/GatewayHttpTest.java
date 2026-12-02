package com.subhrodip.placementportal.gateway;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.micronaut.context.annotation.Property;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
@Property(name = "micronaut.security.token.jwt.claims-validators.issuer",
        value = "https://issuer.example/realms/placement-portal")
@Property(name = "micronaut.security.token.jwt.claims-validators.audience", value = "placement-portal-api")
@Property(name = "micronaut.security.token.jwt.claims-validators.expiration", value = "true")
@Property(name = "micronaut.security.token.jwt.claims-validators.not-before", value = "true")
@Property(name = "PLATFORM_ACCESS_URL", value = "http://127.0.0.1:65535")
@Property(name = "placementportal.telemetry.otlp-endpoint", value = "")
@Property(name = "micronaut.security.token.jwt.signatures.jwks.keycloak.url",
        value = "http://127.0.0.1:65535/test-only-disabled")
@Property(name = "micronaut.security.token.jwt.signatures.secret.test.secret",
        value = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef")
@Property(name = "micronaut.security.token.jwt.signatures.secret.test.jws-algorithm", value = "HS256")
class GatewayHttpTest {
    private static final String TEST_SECRET =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String TEST_ISSUER = "https://issuer.example/realms/placement-portal";
    private static final String TEST_AUDIENCE = "placement-portal-api";

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    void healthIsAnonymous() {
        assertEquals(200, client.toBlocking().exchange(HttpRequest.GET("/api/v1/health")).getStatus().getCode());
    }

    @Test
    void operationalEndpointsRemainAnonymousAndReadinessFailsClosed() {
        assertEquals(200, client.toBlocking().exchange(HttpRequest.GET("/api/v1/liveness")).getStatus().getCode());
        assertEquals(200, client.toBlocking().exchange(HttpRequest.GET("/api/v1/metrics")).getStatus().getCode());
        assertEquals(200, client.toBlocking().exchange(HttpRequest.GET("/prometheus")).getStatus().getCode());

        HttpClientResponseException readiness = assertThrows(HttpClientResponseException.class,
                () -> client.toBlocking().exchange(HttpRequest.GET("/api/v1/readiness")));
        assertEquals(503, readiness.getStatus().getCode());
    }

    @Test
    void unsupportedApiVersionIsAnRfcProblem() {
        String correlationId = "00000000-0000-0000-0000-000000000001";
        HttpClientResponseException failure = assertThrows(HttpClientResponseException.class,
                () -> client.toBlocking().exchange(HttpRequest.GET("/api/v2/health")
                        .header("X-Correlation-Id", correlationId)));

        assertEquals(404, failure.getStatus().getCode());
        assertEquals("application/problem+json", failure.getResponse().getContentType().orElseThrow().toString());
        String problem = failure.getResponse().getBody(String.class).orElseThrow();
        assertTrue(problem.contains("API_VERSION_UNSUPPORTED"), problem);
        assertTrue(problem.contains(correlationId), problem);
    }

    @Test
    void invalidBearerTokenIsAnRfcProblem() {
        HttpClientResponseException failure = assertThrows(HttpClientResponseException.class,
                () -> client.toBlocking().exchange(HttpRequest.GET("/api/v1/topology/institutions")
                        .bearerAuth("not.a.jwt")));

        assertEquals(401, failure.getStatus().getCode());
        assertEquals("application/problem+json", failure.getResponse().getContentType().orElseThrow().toString());
        String problem = failure.getResponse().getBody(String.class).orElseThrow();
        assertTrue(problem.contains("INVALID_TOKEN"), problem);
        assertTrue(problem.contains("requestId"), problem);
    }

    @Test
    void expiredBearerTokenIsAnRfcProblem() throws JOSEException {
        assertInvalidToken(token(Instant.now().minusSeconds(1)));
    }

    @Test
    void wrongIssuerBearerTokenIsAnRfcProblem() throws JOSEException {
        assertInvalidToken(token("https://unexpected.example/realms/other", Instant.now().plusSeconds(60)));
    }

    @Test
    void validSignedTokenReachesDependencyBoundary() throws JOSEException {
        String correlationId = "00000000-0000-0000-0000-000000000001";
        String traceparent = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";
        HttpClientResponseException failure = assertThrows(HttpClientResponseException.class,
                () -> client.toBlocking().exchange(HttpRequest.GET("/api/v1/topology/institutions")
                        .header("X-Correlation-Id", correlationId)
                        .header("traceparent", traceparent)
                        .header("X-Access-Reason", "synthetic test")
                        .bearerAuth(token(Instant.now().plusSeconds(60)))));

        assertEquals(503, failure.getStatus().getCode());
        assertEquals("application/problem+json", failure.getResponse().getContentType().orElseThrow().toString());
        assertEquals(correlationId, failure.getResponse().getHeaders().get("X-Correlation-Id"));
        assertEquals(traceparent, failure.getResponse().getHeaders().get("traceparent"));
        assertTrue(failure.getResponse().getBody(String.class).orElseThrow()
                .contains("DEPENDENCY_UNAVAILABLE"));
    }

    @Test
    void missingTenantContextIsGovernedProblem() throws JOSEException {
        String correlationId = "00000000-0000-0000-0000-000000000001";
        HttpClientResponseException failure = assertThrows(HttpClientResponseException.class,
                () -> client.toBlocking().exchange(HttpRequest.GET("/api/v1/topology/campuses")
                        .header("X-Correlation-Id", correlationId)
                        .header("X-Access-Reason", "synthetic test")
                        .bearerAuth(token(Instant.now().plusSeconds(60)))));

        assertEquals(400, failure.getStatus().getCode());
        assertEquals("application/problem+json", failure.getResponse().getContentType().orElseThrow().toString());
        String problem = failure.getResponse().getBody(String.class).orElseThrow();
        assertTrue(problem.contains("TENANT_CONTEXT_REQUIRED"), problem);
        assertTrue(problem.contains(correlationId), problem);
    }

    private void assertInvalidToken(String token) {
        HttpClientResponseException failure = assertThrows(HttpClientResponseException.class,
                () -> client.toBlocking().exchange(HttpRequest.GET("/api/v1/topology/institutions")
                        .bearerAuth(token)));

        assertEquals(401, failure.getStatus().getCode());
        assertEquals("application/problem+json", failure.getResponse().getContentType().orElseThrow().toString());
        assertTrue(failure.getResponse().getBody(String.class).orElseThrow().contains("INVALID_TOKEN"));
    }

    private static String token(Instant expiration) throws JOSEException {
        return token(TEST_ISSUER, expiration);
    }

    private static String token(String issuer, Instant expiration) throws JOSEException {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject("gateway-test-subject")
                .audience(TEST_AUDIENCE)
                .issueTime(Date.from(Instant.now()))
                .notBeforeTime(Date.from(Instant.now().minusSeconds(1)))
                .expirationTime(Date.from(expiration))
                .build();
        SignedJWT signedJwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        signedJwt.sign(new MACSigner(TEST_SECRET));
        return signedJwt.serialize();
    }
}
