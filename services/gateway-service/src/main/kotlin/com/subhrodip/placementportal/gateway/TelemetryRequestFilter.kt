package com.subhrodip.placementportal.gateway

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
@Filter("/**")
@Order(Ordered.LOWEST_PRECEDENCE)
class TelemetryRequestFilter(private val metrics: TelemetryMetrics) : HttpServerFilter {
    override fun doFilter(request: HttpRequest<*>, chain: ServerFilterChain): Publisher<MutableHttpResponse<*>> =
        Publishers.map(chain.proceed(request)) { response ->
            metrics.record(response.status.code)
            response
        }
}
