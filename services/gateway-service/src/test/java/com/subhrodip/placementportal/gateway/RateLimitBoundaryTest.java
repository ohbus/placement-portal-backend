package com.subhrodip.placementportal.gateway;

import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.filter.ServerFilterChain;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import org.reactivestreams.Publisher;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RateLimitBoundaryTest {
    @Test
    void nonPositiveTrackedKeyLimitIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new RateLimitFilter(Clock.systemUTC(), 0));
    }

    @Test
    void expiredExistingWindowIsReplacedWhenTheSameKeyReturns() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        Clock clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        RateLimitFilter filter = new RateLimitFilter(clock, 1);
        ServerFilterChain chain = ignored -> Publishers.just(HttpResponse.ok());
        HttpRequest<?> request = HttpRequest.GET("/api/v1/topology/institutions");

        assertEquals(200, first(filter.doFilter(request, chain)).getStatus().getCode());
        now.set(Instant.ofEpochSecond(60));
        assertEquals(200, first(filter.doFilter(request, chain)).getStatus().getCode());
    }

    private static MutableHttpResponse<?> first(Publisher<MutableHttpResponse<?>> publisher) {
        AtomicReference<MutableHttpResponse<?>> value = new AtomicReference<>();
        publisher.subscribe(new Subscriber<>() {
            @Override public void onSubscribe(Subscription subscription) { subscription.request(1); }
            @Override public void onNext(MutableHttpResponse<?> response) { value.set(response); }
            @Override public void onError(Throwable throwable) { throw new AssertionError(throwable); }
            @Override public void onComplete() { }
        });
        return value.get();
    }
}
