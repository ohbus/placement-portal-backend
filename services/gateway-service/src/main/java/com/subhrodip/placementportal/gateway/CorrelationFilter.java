package com.subhrodip.placementportal.gateway;

import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.order.Ordered;
import io.micronaut.core.annotation.Order;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Filter;
import io.micronaut.http.filter.HttpServerFilter;
import io.micronaut.http.filter.ServerFilterChain;
import jakarta.inject.Singleton;
import org.reactivestreams.Publisher;

import java.util.UUID;
import java.util.regex.Pattern;

@Singleton
@Filter("/**")
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class CorrelationFilter implements HttpServerFilter {
    private static final Pattern TRACEPARENT = Pattern.compile("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$");

    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        String correlationId = request.getHeaders().get("X-Correlation-Id");
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = UUID.randomUUID().toString();
        } else {
            try {
                UUID.fromString(correlationId);
            } catch (IllegalArgumentException e) {
                return Publishers.just(problem(HttpStatus.BAD_REQUEST, "X-Correlation-Id must be a UUID", UUID.randomUUID().toString()));
            }
        }

        String traceparent = request.getHeaders().get("traceparent");
        if (traceparent != null && !TRACEPARENT.matcher(traceparent).matches()) {
            return Publishers.just(problem(HttpStatus.BAD_REQUEST, "traceparent is invalid", correlationId));
        }

        HttpRequest<?> enriched = request.mutate()
                .header("X-Correlation-Id", correlationId)
                .header("traceparent", traceparent == null ? newTraceparent() : traceparent);
        String finalCorrelationId = correlationId;
        return Publishers.map(chain.proceed(enriched), response -> response
                .header("X-Correlation-Id", finalCorrelationId)
                .header("traceparent", enriched.getHeaders().get("traceparent")));
    }

    private static MutableHttpResponse<ProblemDetails> problem(HttpStatus status, String detail, String correlationId) {
        return HttpResponse.status(status)
                .contentType("application/problem+json")
                .body(ProblemDetails.of(status, detail, correlationId));
    }

    private static String newTraceparent() {
        String traceId = UUID.randomUUID().toString().replace("-", "");
        String spanId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        return "00-" + traceId + "-" + spanId + "-01";
    }
}
