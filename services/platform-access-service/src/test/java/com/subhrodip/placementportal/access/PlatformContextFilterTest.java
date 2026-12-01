package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ProblemDetails;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.filter.ServerFilterChain;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class PlatformContextFilterTest {
    private static final String CORRELATION_ID = "00000000-0000-0000-0000-000000000010";
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Test
    void rejectsMissingEitherContextBeforeCallingRoute() {
        MutableHttpResponse<?> response = first(new PlatformContextFilter().doFilter(
                HttpRequest.GET("/api/v1/topology/institutions"), neverCalled()));

        assertMalformed(response);

        response = first(new PlatformContextFilter().doFilter(HttpRequest.GET("/api/v1/topology/institutions")
                .header("X-Correlation-Id", CORRELATION_ID), neverCalled()));

        assertMalformed(response);
    }

    @Test
    void rejectsMalformedContextBeforeCallingRoute() {
        HttpRequest<?> request = HttpRequest.GET("/api/v1/topology/institutions")
                .header("X-Correlation-Id", CORRELATION_ID)
                .header("traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-0g");

        MutableHttpResponse<?> response = first(new PlatformContextFilter().doFilter(request, neverCalled()));

        assertMalformed(response);

        response = first(new PlatformContextFilter().doFilter(HttpRequest.GET("/api/v1/topology/institutions")
                .header("X-Correlation-Id", "1-1-1-1-1")
                .header("traceparent", TRACEPARENT), neverCalled()));

        assertMalformed(response);
    }

    @Test
    void preservesValidContextAndLeavesHealthProbeUnaffected() {
        PlatformContextFilter filter = new PlatformContextFilter();
        ServerFilterChain chain = ignored -> Publishers.just(HttpResponse.ok());

        MutableHttpResponse<?> validResponse = first(filter.doFilter(HttpRequest.GET("/api/v1/topology/institutions")
                .header("X-Correlation-Id", CORRELATION_ID)
                .header("traceparent", TRACEPARENT), chain));
        assertEquals(200, validResponse.getStatus().getCode());
        assertEquals(200, first(filter.doFilter(HttpRequest.GET("/api/v1/health"), chain)).getStatus().getCode());
    }

    @Test
    void leavesAllOperationalProbesUnaffectedWithoutRequestContext() {
        PlatformContextFilter filter = new PlatformContextFilter();
        ServerFilterChain chain = ignored -> Publishers.just(HttpResponse.ok());

        for (String path : new String[]{"/api/v1/health", "/api/v1/liveness", "/api/v1/readiness",
                "/api/v1/metrics", "/prometheus"}) {
            assertEquals(200, first(filter.doFilter(HttpRequest.GET(path), chain)).getStatus().getCode(), path);
        }
    }

    @Test
    void preservesValidCorrelationInMalformedProblemAndUsesResponseOnlyIdWithoutOne() {
        MutableHttpResponse<?> malformedTrace = first(new PlatformContextFilter().doFilter(
                HttpRequest.GET("/api/v1/topology/institutions")
                        .header("X-Correlation-Id", CORRELATION_ID)
                        .header("traceparent", "invalid"), neverCalled()));
        ProblemDetails withCorrelation = (ProblemDetails) malformedTrace.body();
        assertEquals(CORRELATION_ID, withCorrelation.requestId().toString());
        assertEquals(CORRELATION_ID, withCorrelation.correlationId().toString());

        ProblemDetails withoutCorrelation = (ProblemDetails) first(new PlatformContextFilter().doFilter(
                HttpRequest.GET("/api/v1/topology/institutions"), neverCalled())).body();
        assertNotNull(withoutCorrelation.requestId());
        assertEquals(withoutCorrelation.requestId(), withoutCorrelation.correlationId());
    }

    private static void assertMalformed(MutableHttpResponse<?> response) {
        assertEquals(400, response.getStatus().getCode());
        assertEquals("application/problem+json", response.getContentType().orElseThrow().toString());
        assertEquals("MALFORMED_REQUEST", ((ProblemDetails) response.body()).errorName());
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
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError(exception);
        }
        assertNotNull(value.get());
        return value.get();
    }
}
