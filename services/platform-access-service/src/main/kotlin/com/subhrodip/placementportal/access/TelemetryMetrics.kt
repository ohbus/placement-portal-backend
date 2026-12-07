package com.subhrodip.placementportal.access

import io.micrometer.core.instrument.Counter
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import jakarta.inject.Singleton

@Singleton
class TelemetryMetrics(private val registry: PrometheusMeterRegistry) {
    fun record(statusCode: Int) {
        val statusClass = "${statusCode / 100}xx"
        Counter.builder("placementportal_requests_total")
            .description("HTTP requests handled by platform access")
            .tag("service", "platform-access-service")
            .tag("statusClass", statusClass)
            .register(registry)
            .increment()
    }

    fun scrape(): String = registry.scrape()
}
