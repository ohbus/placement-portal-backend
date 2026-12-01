package com.subhrodip.placementportal.gateway;

import io.micrometer.core.instrument.Counter;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import jakarta.inject.Singleton;

@Singleton
public final class TelemetryMetrics {
    private final PrometheusMeterRegistry registry;

    public TelemetryMetrics(PrometheusMeterRegistry registry) {
        this.registry = registry;
    }

    public void record(int statusCode) {
        String statusClass = (statusCode / 100) + "xx";
        Counter.builder("placementportal_requests_total")
                .description("HTTP requests handled by the gateway")
                .tag("service", "gateway-service")
                .tag("statusClass", statusClass)
                .register(registry)
                .increment();
    }

    public String scrape() {
        return registry.scrape();
    }
}
