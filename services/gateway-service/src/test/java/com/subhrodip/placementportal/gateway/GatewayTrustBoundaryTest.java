package com.subhrodip.placementportal.gateway;

import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.http.client.exceptions.ReadTimeoutException;
import io.micronaut.http.filter.ServerFilterChain;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayTrustBoundaryTest {
    @Test
    void rejectsMalformedTraceparentBeforeCallingTheRoute() {
        CorrelationFilter filter = new CorrelationFilter();
        HttpRequest<?> request = HttpRequest.GET("/api/v1/health")
                .header("traceparent", "not-a-trace");

        MutableHttpResponse<?> response = first(filter.doFilter(request, neverCalled()));

        assertEquals(400, response.getStatus().getCode());
        assertEquals("application/problem+json", response.getContentType().orElseThrow().toString());
    }

    @Test
    void rejectsZeroTraceAndSpanIdsBeforeCallingTheRoute() {
        CorrelationFilter filter = new CorrelationFilter();
        HttpRequest<?> request = HttpRequest.GET("/api/v1/health")
                .header("traceparent", "00-00000000000000000000000000000001-0000000000000000-01");

        MutableHttpResponse<?> response = first(filter.doFilter(request, neverCalled()));

        assertEquals(400, response.getStatus().getCode());
    }

    @Test
    void rejectsZeroTraceIdBeforeCallingTheRoute() {
        CorrelationFilter filter = new CorrelationFilter();
        HttpRequest<?> request = HttpRequest.GET("/api/v1/health")
                .header("traceparent", "00-00000000000000000000000000000000-0000000000000001-01");

        MutableHttpResponse<?> response = first(filter.doFilter(request, neverCalled()));

        assertEquals(400, response.getStatus().getCode());
    }

    @Test
    void rejectsForbiddenTraceparentVersionBeforeCallingTheRoute() {
        CorrelationFilter filter = new CorrelationFilter();
        HttpRequest<?> request = HttpRequest.GET("/api/v1/health")
                .header("traceparent", "ff-0123456789abcdef0123456789abcdef-0123456789abcdef-01");

        MutableHttpResponse<?> response = first(filter.doFilter(request, neverCalled()));

        assertEquals(400, response.getStatus().getCode());
    }

    @Test
    void rejectsNonCanonicalCorrelationIdsBeforeCallingTheRoute() {
        CorrelationFilter filter = new CorrelationFilter();
        HttpRequest<?> request = HttpRequest.GET("/api/v1/health")
                .header("X-Correlation-Id", "{00000000-0000-0000-0000-000000000001}");

        MutableHttpResponse<?> response = first(filter.doFilter(request, neverCalled()));

        assertEquals(400, response.getStatus().getCode());
    }

    @Test
    void mapsMalformedDownstreamProblemToGovernedDependencyError() {
        ProblemDownstreamExceptionHandler handler = new ProblemDownstreamExceptionHandler();
        HttpClientResponseException exception = new HttpClientResponseException(
                "downstream", HttpResponse.badRequest()
                        .contentType("application/problem+json")
                        .body("{\"errorName\":\"ACCESS_DENIED\",\"detail\":\"leak\"}"));

        MutableHttpResponse<?> response = handler.handle(
                HttpRequest.GET("/api/v1/health").header("X-Correlation-Id", "00000000-0000-0000-0000-000000000001"),
                exception);

        assertEquals(503, response.getStatus().getCode());
        assertTrue(response.getBody().orElseThrow().toString().contains("DEPENDENCY_UNAVAILABLE"));
    }

    @Test
    void mapsConnectionFailureToGovernedDependencyError() {
        MutableHttpResponse<?> response = new ProblemDownstreamExceptionHandler().handle(
                HttpRequest.GET("/api/v1/health"), new HttpClientException("connection refused"));

        assertEquals(503, response.getStatus().getCode());
        assertTrue(response.getBody().orElseThrow().toString().contains("DEPENDENCY_UNAVAILABLE"));
    }

    @Test
    void mapsReadTimeoutToGovernedDependencyError() {
        MutableHttpResponse<?> response = new ProblemDownstreamExceptionHandler().handle(
                HttpRequest.GET("/api/v1/health"), ReadTimeoutException.TIMEOUT_EXCEPTION);

        assertEquals(503, response.getStatus().getCode());
        assertTrue(response.getBody().orElseThrow().toString().contains("DEPENDENCY_UNAVAILABLE"));
    }

    @Test
    void configuresBoundedPlatformClientTimeouts() throws Exception {
        String configuration = new String(
                GatewayTrustBoundaryTest.class.getResourceAsStream("/application.yml").readAllBytes(),
                StandardCharsets.UTF_8);

        assertTrue(configuration.contains("connect-timeout: ${PLATFORM_ACCESS_CONNECT_TIMEOUT:2s}"));
        assertTrue(configuration.contains("read-timeout: ${PLATFORM_ACCESS_READ_TIMEOUT:5s}"));
        assertTrue(configuration.contains("request-timeout: ${PLATFORM_ACCESS_REQUEST_TIMEOUT:6s}"));
    }

    @Test
    void forwardsOnlyACompleteCatalogBackedProblem() {
        String problem = "{" +
                "\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\"," +
                "\"title\":\"Access denied\",\"status\":403," +
                "\"detail\":\"You do not have permission to perform this operation.\"," +
                "\"instance\":\"/api/v1/topology\",\"code\":\"AUTHORIZATION_ERROR\"," +
                "\"numericCode\":900201,\"errorName\":\"ACCESS_DENIED\"," +
                "\"source\":\"placement-platform\",\"requestId\":\"00000000-0000-0000-0000-000000000001\",\"correlationId\":\"00000000-0000-0000-0000-000000000001\"," +
                "\"timestamp\":\"2026-01-01T00:00:00Z\",\"messageKey\":\"errors.authorization.denied\"}";
        ProblemDownstreamExceptionHandler handler = new ProblemDownstreamExceptionHandler();
        HttpClientResponseException exception = new HttpClientResponseException(
                "downstream", HttpResponse.status(HttpStatus.FORBIDDEN)
                        .contentType("application/problem+json").body(problem));

        MutableHttpResponse<?> response = handler.handle(
                HttpRequest.GET("/api/v1/health")
                        .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000001"), exception);

        assertEquals(403, response.getStatus().getCode());
        assertEquals(problem, response.getBody(String.class).orElseThrow());
    }

    @Test
    void rejectsDownstreamProblemWithMismatchedStatus() {
        String problem = "{" +
                "\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\"," +
                "\"title\":\"Access denied\",\"status\":500," +
                "\"detail\":\"You do not have permission to perform this operation.\"," +
                "\"code\":\"AUTHORIZATION_ERROR\",\"numericCode\":900201,\"errorName\":\"ACCESS_DENIED\"," +
                "\"source\":\"placement-platform\",\"requestId\":\"00000000-0000-0000-0000-000000000001\",\"correlationId\":\"00000000-0000-0000-0000-000000000001\"," +
                "\"timestamp\":\"2026-01-01T00:00:00Z\",\"messageKey\":\"errors.authorization.denied\"}";
        HttpClientResponseException exception = new HttpClientResponseException(
                "downstream", HttpResponse.status(HttpStatus.FORBIDDEN)
                        .contentType("application/problem+json").body(problem));

        MutableHttpResponse<?> response = new ProblemDownstreamExceptionHandler().handle(
                HttpRequest.GET("/api/v1/health")
                        .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000001"), exception);

        assertEquals(503, response.getStatus().getCode());
        assertTrue(response.getBody(String.class).orElseThrow().contains("DEPENDENCY_UNAVAILABLE"));
    }

    @Test
    void rejectsDownstreamProblemWithInvalidViolationMessageKeys() {
        String problem = "{" +
                "\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\"," +
                "\"title\":\"Access denied\",\"status\":403," +
                "\"detail\":\"You do not have permission to perform this operation.\"," +
                "\"code\":\"AUTHORIZATION_ERROR\",\"numericCode\":900201,\"errorName\":\"ACCESS_DENIED\"," +
                "\"source\":\"placement-platform\",\"requestId\":\"00000000-0000-0000-0000-000000000001\",\"correlationId\":\"00000000-0000-0000-0000-000000000001\"," +
                "\"timestamp\":\"2026-01-01T00:00:00Z\",\"messageKey\":\"errors.authorization.denied\"," +
                "\"violations\":[{\"field\":\"name\",\"message\":\"invalid\",\"messageKey\":\"Errors.Invalid\"}," +
                "{\"field\":\"name\",\"message\":\"invalid\",\"messageKey\":\"\"}," +
                "{\"field\":\"name\",\"message\":\"invalid\",\"messageKey\":\"" + "a".repeat(161) + "\"}]}";
        HttpClientResponseException exception = new HttpClientResponseException(
                "downstream", HttpResponse.status(HttpStatus.FORBIDDEN)
                        .contentType("application/problem+json").body(problem));

        MutableHttpResponse<?> response = new ProblemDownstreamExceptionHandler().handle(
                HttpRequest.GET("/api/v1/health")
                        .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000001"), exception);

        assertEquals(503, response.getStatus().getCode());
        assertTrue(response.getBody(String.class).orElseThrow().contains("DEPENDENCY_UNAVAILABLE"));
    }

    @Test
    void rejectsGovernedDownstreamProblemWithMismatchedCorrelation() {
        String problem = "{" +
                "\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\"," +
                "\"title\":\"Access denied\",\"status\":403," +
                "\"detail\":\"You do not have permission to perform this operation.\"," +
                "\"code\":\"AUTHORIZATION_ERROR\",\"numericCode\":900201,\"errorName\":\"ACCESS_DENIED\"," +
                "\"source\":\"placement-platform\",\"requestId\":\"00000000-0000-0000-0000-000000000001\",\"correlationId\":\"00000000-0000-0000-0000-000000000002\"," +
                "\"timestamp\":\"2026-01-01T00:00:00Z\",\"messageKey\":\"errors.authorization.denied\"}";
        HttpClientResponseException exception = new HttpClientResponseException(
                "downstream", HttpResponse.status(HttpStatus.FORBIDDEN)
                        .contentType("application/problem+json").body(problem));

        MutableHttpResponse<?> response = new ProblemDownstreamExceptionHandler().handle(
                HttpRequest.GET("/api/v1/health")
                        .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000001"), exception);

        assertEquals(503, response.getStatus().getCode());
        assertTrue(response.getBody(String.class).orElseThrow().contains("DEPENDENCY_UNAVAILABLE"));
    }

    @Test
    void rejectsDownstreamProblemWithOversizedInstance() {
        String problem = "{" +
                "\"type\":\"https://contracts.placementportal.local/errors/ACCESS_DENIED\"," +
                "\"title\":\"Access denied\",\"status\":403," +
                "\"detail\":\"You do not have permission to perform this operation.\"," +
                "\"instance\":\"/" + "x".repeat(256) + "\"," +
                "\"code\":\"AUTHORIZATION_ERROR\",\"numericCode\":900201,\"errorName\":\"ACCESS_DENIED\"," +
                "\"source\":\"placement-platform\",\"requestId\":\"00000000-0000-0000-0000-000000000001\",\"correlationId\":\"00000000-0000-0000-0000-000000000001\"," +
                "\"timestamp\":\"2026-01-01T00:00:00Z\",\"messageKey\":\"errors.authorization.denied\"}";
        HttpClientResponseException exception = new HttpClientResponseException(
                "downstream", HttpResponse.status(HttpStatus.FORBIDDEN)
                        .contentType("application/problem+json").body(problem));

        MutableHttpResponse<?> response = new ProblemDownstreamExceptionHandler().handle(
                HttpRequest.GET("/api/v1/health")
                        .header("X-Correlation-Id", "00000000-0000-0000-0000-000000000001"), exception);

        assertEquals(503, response.getStatus().getCode());
        assertTrue(response.getBody(String.class).orElseThrow().contains("DEPENDENCY_UNAVAILABLE"));
    }

    @Test
    void unexpectedFailuresReturnOnlyTheGovernedProblem() {
        MutableHttpResponse<?> response = new ProblemUnexpectedExceptionHandler().handle(
                HttpRequest.GET("/api/v1/health"),
                new IllegalStateException("password=synthetic-secret"));

        String body = response.getBody(String.class).orElseThrow();
        assertEquals(500, response.getStatus().getCode());
        assertTrue(body.contains("UNEXPECTED_INTERNAL_ERROR"));
        assertFalse(body.contains("synthetic-secret"));
    }

    @Test
    void rejectsUnsupportedApiVersionWithoutCallingBusinessRoutes() {
        ApiVersionFilter filter = new ApiVersionFilter();
        MutableHttpResponse<?> response = first(filter.doFilter(HttpRequest.GET("/api/v2/health"), neverCalled()));

        assertEquals(404, response.getStatus().getCode());
    }

    @Test
    void rateLimitsAKeyAfterTheConfiguredWindowBudget() {
        RateLimitFilter filter = new RateLimitFilter(Clock.systemUTC());
        HttpRequest<?> request = HttpRequest.GET("/api/v1/topology/institutions")
                .header("Authorization", "Bearer synthetic");
        ServerFilterChain chain = ignored -> Publishers.just(HttpResponse.ok());

        for (int i = 0; i < 120; i++) {
            assertEquals(200, first(filter.doFilter(request, chain)).getStatus().getCode());
        }
        MutableHttpResponse<?> limited = first(filter.doFilter(request, chain));
        assertEquals(429, limited.getStatus().getCode());
        assertNotNull(limited.getHeaders().get("Retry-After"));
    }

    @Test
    void excludesHealthFromRateLimiting() {
        RateLimitFilter filter = new RateLimitFilter(Clock.systemUTC());
        HttpRequest<?> request = HttpRequest.GET("/api/v1/health");
        ServerFilterChain chain = ignored -> Publishers.just(HttpResponse.ok());

        for (int i = 0; i < 121; i++) {
            assertEquals(200, first(filter.doFilter(request, chain)).getStatus().getCode());
        }
    }

    @Test
    void metricsAreExcludedFromRateLimiting() {
        RateLimitFilter filter = new RateLimitFilter(Clock.systemUTC());
        ServerFilterChain chain = ignored -> Publishers.just(HttpResponse.ok());

        for (String path : new String[]{"/api/v1/liveness", "/api/v1/readiness", "/api/v1/metrics", "/prometheus"}) {
            HttpRequest<?> request = HttpRequest.GET(path);
            for (int i = 0; i < 121; i++) {
                assertEquals(200, first(filter.doFilter(request, chain)).getStatus().getCode());
            }
        }
    }

    @Test
    void failsClosedWhenTheTrackedKeyBoundIsFull() {
        RateLimitFilter filter = new RateLimitFilter(Clock.systemUTC(), 2);
        ServerFilterChain chain = ignored -> Publishers.just(HttpResponse.ok());

        assertEquals(200, first(filter.doFilter(
                HttpRequest.GET("/api/v1/topology/institutions").header("Authorization", "Bearer first"), chain))
                .getStatus().getCode());
        assertEquals(200, first(filter.doFilter(
                HttpRequest.GET("/api/v1/topology/institutions").header("Authorization", "Bearer second"), chain))
                .getStatus().getCode());

        MutableHttpResponse<?> saturated = first(filter.doFilter(
                HttpRequest.GET("/api/v1/topology/institutions").header("Authorization", "Bearer third"), chain));

        assertEquals(429, saturated.getStatus().getCode());
        assertNotNull(saturated.getHeaders().get("Retry-After"));
    }

    @Test
    void evictsExpiredWindowsBeforeAdmittingNewKeys() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneId.of("UTC");
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        RateLimitFilter filter = new RateLimitFilter(clock, 2);
        ServerFilterChain chain = ignored -> Publishers.just(HttpResponse.ok());

        assertEquals(200, first(filter.doFilter(
                HttpRequest.GET("/api/v1/topology/institutions").header("Authorization", "Bearer first"), chain))
                .getStatus().getCode());
        assertEquals(200, first(filter.doFilter(
                HttpRequest.GET("/api/v1/topology/institutions").header("Authorization", "Bearer second"), chain))
                .getStatus().getCode());

        now.set(Instant.ofEpochSecond(60));
        assertEquals(200, first(filter.doFilter(
                HttpRequest.GET("/api/v1/topology/institutions").header("Authorization", "Bearer third"), chain))
                .getStatus().getCode());
    }

    private static ServerFilterChain neverCalled() {
        return ignored -> { throw new AssertionError("route should not be called"); };
    }

    private static MutableHttpResponse<?> first(Publisher<MutableHttpResponse<?>> publisher) {
        AtomicReference<MutableHttpResponse<?>> value = new AtomicReference<>();
        CountDownLatch completed = new CountDownLatch(1);
        publisher.subscribe(new Subscriber<MutableHttpResponse<?>>() {
            @Override public void onSubscribe(Subscription subscription) { subscription.request(1); }
            @Override public void onNext(MutableHttpResponse<?> response) { value.set(response); }
            @Override public void onError(Throwable throwable) { completed.countDown(); }
            @Override public void onComplete() { completed.countDown(); }
        });
        try {
            if (!completed.await(2, TimeUnit.SECONDS)) {
                throw new AssertionError("publisher did not complete");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
        assertNotNull(value.get());
        return value.get();
    }
}
