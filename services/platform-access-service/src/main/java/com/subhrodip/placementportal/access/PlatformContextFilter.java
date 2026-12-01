package com.subhrodip.placementportal.access;

import io.micronaut.core.annotation.Order;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.order.Ordered;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import jakarta.inject.Singleton;
import org.slf4j.MDC;
import org.reactivestreams.Publisher;

@Singleton
@Filter("/api/v1/**")
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class PlatformContextFilter implements HttpServerFilter {
    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        if (isOperationalProbe(request.getPath())) {
            return chain.proceed(request);
        }

        PlatformContextValidator.Validation context = PlatformContextValidator.validate(
                request.getHeaders().get("X-Correlation-Id"), request.getHeaders().get("traceparent"));
        if (!context.valid()) {
            return Publishers.just(PlatformContextValidator.malformed(context));
        }
        String traceparent = request.getHeaders().get("traceparent");
        MDC.put("correlation_id", context.correlationId().toString());
        MDC.put("traceparent", traceparent);
        return Publishers.map(chain.proceed(request), response -> {
            try {
                return response.header("X-Correlation-Id", context.correlationId().toString())
                        .header("traceparent", traceparent);
            } finally {
                MDC.remove("correlation_id");
                MDC.remove("traceparent");
            }
        });
    }

    private static boolean isOperationalProbe(String path) {
        return "/api/v1/health".equals(path)
                || "/api/v1/liveness".equals(path)
                || "/api/v1/readiness".equals(path)
                || "/api/v1/metrics".equals(path)
                || "/prometheus".equals(path);
    }
}
