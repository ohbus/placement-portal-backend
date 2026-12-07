package com.subhrodip.placementportal.gateway

import com.subhrodip.placementportal.errors.ErrorCatalog
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.core.annotation.Order
import io.micronaut.core.order.Ordered
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Filter
import io.micronaut.http.filter.HttpServerFilter
import io.micronaut.http.filter.ServerFilterChain
import jakarta.inject.Singleton
import org.reactivestreams.Publisher

@Singleton
@Filter("/api/**")
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
class ApiVersionFilter : HttpServerFilter {
    override fun doFilter(request: HttpRequest<*>, chain: ServerFilterChain): Publisher<MutableHttpResponse<*>> =
        if (request.path == "/api/v1" || request.path.startsWith("/api/v1/")) {
            chain.proceed(request)
        } else {
            Publishers.just(ProblemResponses.of(ErrorCatalog.API_VERSION_UNSUPPORTED, request.headers["X-Correlation-Id"]))
        }
}
