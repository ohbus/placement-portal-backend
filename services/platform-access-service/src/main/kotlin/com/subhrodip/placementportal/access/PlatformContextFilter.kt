package com.subhrodip.placementportal.access

import io.micronaut.context.propagation.slf4j.MdcPropagationContext
import io.micronaut.core.annotation.Order
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.core.order.Ordered
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Filter
import io.micronaut.http.filter.HttpServerFilter
import io.micronaut.http.filter.ServerFilterChain
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import org.slf4j.MDC

@Singleton
@Filter("/api/v1/**")
@Order(Ordered.HIGHEST_PRECEDENCE)
class PlatformContextFilter : HttpServerFilter {
    override fun doFilter(request: HttpRequest<*>, chain: ServerFilterChain): Publisher<MutableHttpResponse<*>> {
        if (isOperationalProbe(request.path)) {
            return chain.proceed(request)
        }

        val context = PlatformContextValidator.validate(
            request.headers["X-Correlation-Id"],
            request.headers["traceparent"]
        )
        if (!context.valid()) {
            return Publishers.just(PlatformContextValidator.malformed(context))
        }
        val correlationId = context.correlationId!!.toString()
        val traceparent = request.headers["traceparent"]!!
        val mdc = HashMap<String, String>()
        val previous = MDC.getCopyOfContextMap()
        if (previous != null) {
            mdc.putAll(previous)
        }
        mdc["correlation_id"] = correlationId
        mdc["traceparent"] = traceparent
        val propagation = PropagatedContext.getOrEmpty().plus(MdcPropagationContext(mdc))
        val response = propagation.propagate<Publisher<MutableHttpResponse<*>>> {
            Publishers.map(chain.proceed(request)) { value ->
                value.header("X-Correlation-Id", correlationId)
                    .header("traceparent", traceparent)
            }
        }
        return Publisher { subscriber ->
            propagation.propagate {
                response.subscribe(object : Subscriber<MutableHttpResponse<*>> {
                    override fun onSubscribe(subscription: Subscription) {
                        propagation.propagate {
                            subscriber.onSubscribe(object : Subscription {
                                override fun request(amount: Long) {
                                    propagation.propagate { subscription.request(amount) }
                                }

                                override fun cancel() {
                                    propagation.propagate { subscription.cancel() }
                                }
                            })
                        }
                    }

                    override fun onNext(value: MutableHttpResponse<*>) {
                        propagation.propagate { subscriber.onNext(value) }
                    }

                    override fun onError(error: Throwable) {
                        propagation.propagate { subscriber.onError(error) }
                    }

                    override fun onComplete() {
                        propagation.propagate { subscriber.onComplete() }
                    }
                })
            }
        }
    }

    companion object {
        private fun isOperationalProbe(path: String): Boolean {
            return path == "/api/v1/health" ||
                path == "/api/v1/liveness" ||
                path == "/api/v1/readiness" ||
                path == "/api/v1/metrics" ||
                path == "/prometheus"
        }
    }
}
