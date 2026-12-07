package com.subhrodip.placementportal.communication

import io.micrometer.core.instrument.Counter
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import jakarta.inject.Singleton

@Singleton
class DeliveryMetrics(private val registry: PrometheusMeterRegistry) {
    fun record(outcome: String) {
        Counter.builder("placementportal_notice_delivery_total")
            .description("Communication notice delivery outcomes")
            .tag("service", "communication-service")
            .tag("outcome", outcome)
            .register(registry)
            .increment()
    }

    fun scrape(): String = registry.scrape()
}
