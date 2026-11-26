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
import org.reactivestreams.Publisher;

@Singleton
@Filter("/api/v1/**")
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class PlatformContextFilter implements HttpServerFilter {
    @Override
    public Publisher<MutableHttpResponse<?>> doFilter(HttpRequest<?> request, ServerFilterChain chain) {
        if ("/api/v1/health".equals(request.getPath())) {
            return chain.proceed(request);
        }

        PlatformContextValidator.Validation context = PlatformContextValidator.validate(
                request.getHeaders().get("X-Correlation-Id"), request.getHeaders().get("traceparent"));
        if (!context.valid()) {
            return Publishers.just(PlatformContextValidator.malformed(context));
        }
        return chain.proceed(request);
    }
}
