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

@Singleton
@Filter("/api/**")
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public final class ApiVersionFilter implements HttpServerFilter {
    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        if (request.getPath().equals("/api/v1") || request.getPath().startsWith("/api/v1/")) {
            return chain.proceed(request);
        }
        String correlationId = request.getHeaders().get("X-Correlation-Id");
        return Publishers.just(HttpResponse.status(HttpStatus.NOT_FOUND)
                .contentType("application/problem+json")
                .body(ProblemDetails.of(HttpStatus.NOT_FOUND, "unsupported API version", correlationId)));
    }
}
