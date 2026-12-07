package com.subhrodip.placementportal.gateway

import io.micronaut.core.async.publisher.Publishers
import io.micronaut.http.HttpAttributes
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.filter.ServerFilterChain
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal class RateLimitBoundaryTest {
    @Test
    fun nonPositiveTrackedKeyLimitIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { RateLimitFilter(Clock.systemUTC(), 0) }
    }

    @Test
    fun expiredExistingWindowIsReplacedWhenTheSameKeyReturns() {
        val now = AtomicReference(Instant.EPOCH)
        val clock = object : Clock() {
            override fun getZone(): ZoneId = ZoneId.of("UTC")
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant(): Instant = now.get()
        }
        val filter = RateLimitFilter(clock, 1)
        val chain = ServerFilterChain { Publishers.just(HttpResponse.ok<Any>()) }
        val request = HttpRequest.GET<Any>("/api/v1/topology/institutions")

        assertEquals(200, first(filter.doFilter(request, chain)).status.code)
        now.set(Instant.ofEpochSecond(60))
        assertEquals(200, first(filter.doFilter(request, chain)).status.code)
    }

    @Test
    fun concurrentlyEvictedExpiredKeyIsReadmittedWhenCapacityRemains() {
        val now = AtomicReference(Instant.EPOCH)
        val clock = object : Clock() {
            override fun getZone(): ZoneId = ZoneId.of("UTC")
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant(): Instant = now.get()
        }
        val filter = RateLimitFilter(clock, 2)
        val chain = ServerFilterChain { Publishers.just(HttpResponse.ok<Any>()) }
        val firstRequest = HttpRequest.GET<Any>("/api/v1/topology/institutions")
            .setAttribute(HttpAttributes.PRINCIPAL, Authentication.build("first"))
        val secondRequest = HttpRequest.GET<Any>("/api/v1/topology/institutions")
            .setAttribute(HttpAttributes.PRINCIPAL, Authentication.build("second"))
        val thirdRequest = HttpRequest.GET<Any>("/api/v1/topology/institutions")
            .setAttribute(HttpAttributes.PRINCIPAL, Authentication.build("third"))

        val executor = Executors.newFixedThreadPool(2)
        try {
            for (iteration in 0L until 50L) {
                now.set(Instant.ofEpochSecond(iteration * 120))
                assertEquals(200, first(filter.doFilter(firstRequest, chain)).status.code)
                assertEquals(200, first(filter.doFilter(secondRequest, chain)).status.code)

                now.set(Instant.ofEpochSecond(iteration * 120 + 60))
                val gate = CountDownLatch(1)
                val firstStatus = executor.submit<Int> {
                    gate.await()
                    first(filter.doFilter(firstRequest, chain)).status.code
                }
                val thirdStatus = executor.submit<Int> {
                    gate.await()
                    first(filter.doFilter(thirdRequest, chain)).status.code
                }
                gate.countDown()
                assertEquals(200, firstStatus.get(5, TimeUnit.SECONDS))
                assertEquals(200, thirdStatus.get(5, TimeUnit.SECONDS))
            }
        } finally {
            executor.shutdownNow()
        }
    }

    companion object {
        private fun first(publisher: Publisher<MutableHttpResponse<*>>): MutableHttpResponse<*> {
            val value = AtomicReference<MutableHttpResponse<*>>()
            publisher.subscribe(object : Subscriber<MutableHttpResponse<*>> {
                override fun onSubscribe(subscription: Subscription) {
                    subscription.request(1)
                }

                override fun onNext(response: MutableHttpResponse<*>) {
                    value.set(response)
                }

                override fun onError(throwable: Throwable) {
                    throw AssertionError(throwable)
                }

                override fun onComplete() {}
            })
            return value.get()
        }
    }
}
