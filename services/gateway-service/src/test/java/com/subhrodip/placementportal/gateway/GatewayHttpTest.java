package com.subhrodip.placementportal.gateway;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
class GatewayHttpTest {
    @Inject
    @Client("/")
    HttpClient client;

    @Test
    void healthIsAnonymous() {
        assertEquals(200, client.toBlocking().exchange(HttpRequest.GET("/api/v1/health")).getStatus().getCode());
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
}
