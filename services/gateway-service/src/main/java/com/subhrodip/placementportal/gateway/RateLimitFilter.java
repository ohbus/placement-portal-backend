package com.subhrodip.placementportal.gateway;

import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.annotation.Order;
import io.micronaut.core.order.Ordered;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import jakarta.inject.Singleton;
import org.reactivestreams.Publisher;

import java.time.Clock;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Singleton
@Filter("/api/v1/**")
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public final class RateLimitFilter implements HttpServerFilter {
    // shortcut: in-memory limits are per gateway instance; replace with a shared limiter before horizontal scaling.
    private static final int MAX_REQUESTS = 120;
    private static final long WINDOW_SECONDS = 60;

    private final Clock clock;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public RateLimitFilter() {
        this(Clock.systemUTC());
    }

    RateLimitFilter(Clock clock) {
        this.clock = clock;
    }

    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        if (request.getPath().equals("/api/v1/health") || request.getPath().equals("/api/v1/metrics")) {
            return chain.proceed(request);
        }
        String key = request.getHeaders().get("Authorization");
        if (key == null || key.isBlank()) {
            key = request.getRemoteAddress().getHostString();
        } else {
            key = digest(key);
        }
        long now = Instant.now(clock).getEpochSecond();
        Window next = windows.compute(key, (ignored, current) -> {
            if (current == null || now - current.startedAt >= WINDOW_SECONDS) {
                return new Window(now, 1);
            }
            return new Window(current.startedAt, current.count + 1);
        });
        if (next.count > MAX_REQUESTS) {
            String correlationId = request.getHeaders().get("X-Correlation-Id");
            return Publishers.just(HttpResponse.status(HttpStatus.TOO_MANY_REQUESTS)
                    .contentType("application/problem+json")
                    .header("Retry-After", Long.toString(WINDOW_SECONDS - (now - next.startedAt)))
                    .body(ProblemDetails.of(HttpStatus.TOO_MANY_REQUESTS, "rate limit exceeded", correlationId)));
        }
        return chain.proceed(request);
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder result = new StringBuilder(bytes.length * 2);
            for (byte item : bytes) {
                result.append(String.format("%02x", item));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private record Window(long startedAt, int count) {
    }
}
