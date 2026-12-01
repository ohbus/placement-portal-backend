package com.subhrodip.placementportal.gateway;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.GovernedException;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.annotation.Order;
import io.micronaut.core.order.Ordered;
import io.micronaut.http.HttpRequest;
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
    private static final int MAX_REQUESTS = 120;
    private static final long WINDOW_SECONDS = 60;
    private static final int MAX_TRACKED_KEYS = 10_000;

    private final Clock clock;
    private final int maxTrackedKeys;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public RateLimitFilter() {
        this(Clock.systemUTC(), MAX_TRACKED_KEYS);
    }

    RateLimitFilter(Clock clock) {
        this(clock, MAX_TRACKED_KEYS);
    }

    RateLimitFilter(Clock clock, int maxTrackedKeys) {
        if (maxTrackedKeys < 1) {
            throw new IllegalArgumentException("maxTrackedKeys must be positive");
        }
        this.clock = clock;
        this.maxTrackedKeys = maxTrackedKeys;
    }

    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        if (request.getPath().equals("/api/v1/health")
                || request.getPath().equals("/api/v1/liveness")
                || request.getPath().equals("/api/v1/readiness")
                || request.getPath().equals("/api/v1/metrics")
                || request.getPath().equals("/prometheus")) {
            return chain.proceed(request);
        }
        String key = request.getHeaders().get("Authorization");
        if (key == null || key.isBlank()) {
            key = request.getRemoteAddress().getHostString();
        } else {
            key = digest(key);
        }
        long now = Instant.now(clock).getEpochSecond();
        Window next = updateWindow(key, now);
        if (next == null) {
            return Publishers.just(ProblemResponses.of(ErrorCatalog.RATE_LIMIT_EXCEEDED, correlationId(request))
                    .header("Retry-After", Long.toString(WINDOW_SECONDS)));
        }
        if (next.count > MAX_REQUESTS) {
            String correlationId = request.getHeaders().get("X-Correlation-Id");
            return Publishers.just(ProblemResponses.of(ErrorCatalog.RATE_LIMIT_EXCEEDED, correlationId)
                    .header("Retry-After", Long.toString(WINDOW_SECONDS - (now - next.startedAt))));
        }
        return chain.proceed(request);
    }

    private Window updateWindow(String key, long now) {
        Window current = windows.get(key);
        if (current != null) {
            return windows.computeIfPresent(key, (ignored, existing) -> {
                if (now - existing.startedAt >= WINDOW_SECONDS) {
                    return new Window(now, 1);
                }
                return new Window(existing.startedAt, existing.count + 1);
            });
        }
        synchronized (windows) {
            current = windows.get(key);
            if (current != null) {
                if (now - current.startedAt >= WINDOW_SECONDS) {
                    Window next = new Window(now, 1);
                    windows.put(key, next);
                    return next;
                }
                Window next = new Window(current.startedAt, current.count + 1);
                windows.put(key, next);
                return next;
            }

            windows.entrySet().removeIf(entry -> now - entry.getValue().startedAt >= WINDOW_SECONDS);
            if (windows.size() >= maxTrackedKeys) {
                return null;
            }
            Window next = new Window(now, 1);
            windows.put(key, next);
            return next;
        }
    }

    private static String correlationId(HttpRequest<?> request) {
        return request.getHeaders().get("X-Correlation-Id");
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
            throw new GovernedException(ErrorCatalog.UNEXPECTED_INTERNAL_ERROR, e);
        }
    }

    private record Window(long startedAt, int count) {
    }
}
