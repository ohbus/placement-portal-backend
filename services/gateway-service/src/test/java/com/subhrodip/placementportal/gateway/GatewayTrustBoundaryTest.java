package com.subhrodip.placementportal.gateway;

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
    void rejectsUnsupportedApiVersionWithoutCallingBusinessRoutes() {
        ApiVersionFilter filter = new ApiVersionFilter();
        MutableHttpResponse<?> response = first(filter.doFilter(HttpRequest.GET("/api/v2/health"), neverCalled()));

        assertEquals(404, response.getStatus().getCode());
    }

    @Test
    void rateLimitsAKeyAfterTheConfiguredWindowBudget() {
        RateLimitFilter filter = new RateLimitFilter(java.time.Clock.systemUTC());
        HttpRequest<?> request = HttpRequest.GET("/api/v1/topology/institutions")
                .header("Authorization", "Bearer synthetic");
        ServerFilterChain chain = ignored -> Publishers.just(HttpResponse.ok());

        for (int i = 0; i < 120; i++) {
            assertEquals(200, first(filter.doFilter(request, chain)).getStatus().getCode());
        }
        assertEquals(429, first(filter.doFilter(request, chain)).getStatus().getCode());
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
