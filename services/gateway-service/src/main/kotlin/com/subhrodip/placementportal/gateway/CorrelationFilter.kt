package com.subhrodip.placementportal.gateway

import com.subhrodip.placementportal.errors.ErrorCatalog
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
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.util.UUID
import java.util.regex.Pattern

@Singleton
@Filter("/**")
@Order(Ordered.HIGHEST_PRECEDENCE)
class CorrelationFilter @Inject constructor(ignored: GatewayTelemetry?) : HttpServerFilter {
    constructor() : this(null)

    override fun doFilter(request: HttpRequest<*>, chain: ServerFilterChain): Publisher<MutableHttpResponse<*>> {
        var correlationId = request.headers["X-Correlation-Id"]
        if (correlationId.isNullOrBlank()) {
            correlationId = UUID.randomUUID().toString()
        } else if (!isCanonicalUuid(correlationId)) {
            return Publishers.just(ProblemResponses.of(ErrorCatalog.MALFORMED_REQUEST, UUID.randomUUID().toString()))
        }

        val traceparent = request.headers["traceparent"]
        if (traceparent != null && !isValidTraceparent(traceparent)) {
            return Publishers.just(ProblemResponses.of(ErrorCatalog.MALFORMED_REQUEST, correlationId))
        }

        val finalCorrelationId = correlationId
        val requestedTraceparent = traceparent ?: newTraceparent()
        val span = GatewayTelemetry.startServerSpan(request.methodName, requestedTraceparent, finalCorrelationId)
        val finalTraceparent = GatewayTelemetry.propagatedTraceparent(span, requestedTraceparent)
        val enriched = request.mutate()
            .header("X-Correlation-Id", finalCorrelationId)
            .header("traceparent", finalTraceparent)
        val traceId = span.spanContext.traceId
        val spanId = span.spanContext.spanId
        val mdc = HashMap<String, String>()
        val previous = MDC.getCopyOfContextMap()
        if (previous != null) {
            mdc.putAll(previous)
        }
        mdc["correlation_id"] = finalCorrelationId
        mdc["traceparent"] = finalTraceparent
        if (traceId.isNotBlank()) {
            mdc["trace_id"] = traceId
            mdc["span_id"] = spanId
        }
        val propagation = PropagatedContext.getOrEmpty().plus(MdcPropagationContext(mdc))
        val response = propagation.propagate<Publisher<MutableHttpResponse<*>>> {
            try {
                GatewayTelemetry.makeCurrent(span).use {
                    LOG.info("request received correlation_id={}", finalCorrelationId)
                    Publishers.map(chain.proceed(enriched)) { value ->
                        value.header("X-Correlation-Id", finalCorrelationId)
                            .header("traceparent", finalTraceparent)
                    }
                }
            } catch (exception: RuntimeException) {
                GatewayTelemetry.markFailure(span)
                span.end()
                throw exception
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
                                    span.end()
                                }
                            })
                        }
                    }

                    override fun onNext(value: MutableHttpResponse<*>) {
                        propagation.propagate { subscriber.onNext(value) }
                    }

                    override fun onError(error: Throwable) {
                        GatewayTelemetry.markFailure(span)
                        span.end()
                        propagation.propagate { subscriber.onError(error) }
                    }

                    override fun onComplete() {
                        span.end()
                        propagation.propagate { subscriber.onComplete() }
                    }
                })
            }
        }
    }

    companion object {
        private val TRACEPARENT = Pattern.compile("^[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$")
        private val LOG = LoggerFactory.getLogger(CorrelationFilter::class.java)

        private fun newTraceparent(): String {
            val traceId = UUID.randomUUID().toString().replace("-", "")
            val spanId = UUID.randomUUID().toString().replace("-", "").substring(0, 16)
            return "00-$traceId-$spanId-01"
        }

        private fun isCanonicalUuid(value: String): Boolean {
            return try {
                val uuid = UUID.fromString(value)
                uuid.toString().equals(value, ignoreCase = true)
            } catch (_: IllegalArgumentException) {
                false
            }
        }

        private fun isValidTraceparent(value: String): Boolean {
            if (!TRACEPARENT.matcher(value).matches()) {
                return false
            }
            val parts = value.split("-")
            if (parts[0] != "00") {
                return false
            }
            return !isAllZero(parts[1]) && !isAllZero(parts[2])
        }

        private fun isAllZero(value: String): Boolean = value.chars().allMatch { it == '0'.code }
    }
}
