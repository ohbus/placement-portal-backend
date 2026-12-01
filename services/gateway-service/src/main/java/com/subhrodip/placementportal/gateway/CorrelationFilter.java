package com.subhrodip.placementportal.gateway;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.order.Ordered;
import io.micronaut.core.annotation.Order;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import jakarta.inject.Singleton;
import org.slf4j.MDC;
import org.reactivestreams.Publisher;

import java.util.UUID;
import java.util.regex.Pattern;

@Singleton
@Filter("/**")
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class CorrelationFilter implements HttpServerFilter {
    private static final Pattern TRACEPARENT = Pattern.compile("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");

    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        String correlationId = request.getHeaders().get("X-Correlation-Id");
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        } else {
            if (!isCanonicalUuid(correlationId)) {
                return Publishers.just(ProblemResponses.of(ErrorCatalog.MALFORMED_REQUEST, UUID.randomUUID().toString()));
            }
        }

        String traceparent = request.getHeaders().get("traceparent");
        if (traceparent != null && !isValidTraceparent(traceparent)) {
            return Publishers.just(ProblemResponses.of(ErrorCatalog.MALFORMED_REQUEST, correlationId));
        }

        HttpRequest<?> enriched = request.mutate()
                .header("X-Correlation-Id", correlationId)
                .header("traceparent", traceparent == null ? newTraceparent() : traceparent);
        String finalCorrelationId = correlationId;
        String finalTraceparent = enriched.getHeaders().get("traceparent");
        MDC.put("correlation_id", finalCorrelationId);
        MDC.put("traceparent", finalTraceparent);
        return Publishers.map(chain.proceed(enriched), response -> {
            try {
                return response.header("X-Correlation-Id", finalCorrelationId)
                        .header("traceparent", finalTraceparent);
            } finally {
                MDC.remove("correlation_id");
                MDC.remove("traceparent");
            }
        });
    }

    private static String newTraceparent() {
        String traceId = UUID.randomUUID().toString().replace("-", "");
        String spanId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        return "00-" + traceId + "-" + spanId + "-01";
    }

    private static boolean isCanonicalUuid(String value) {
        try {
            UUID uuid = UUID.fromString(value);
            return uuid.toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static boolean isValidTraceparent(String value) {
        if (!TRACEPARENT.matcher(value).matches()) {
            return false;
        }
        String[] parts = value.split("-");
        if (!"00".equals(parts[0]) || "ff".equals(parts[0])) {
            return false;
        }
        return !isAllZero(parts[1]) && !isAllZero(parts[2]);
    }

    private static boolean isAllZero(String value) {
        return value.chars().allMatch(character -> character == '0');
    }
}
