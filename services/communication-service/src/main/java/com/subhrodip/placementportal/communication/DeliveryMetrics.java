package com.subhrodip.placementportal.communication;

import io.micrometer.core.instrument.Counter;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import jakarta.inject.Singleton;

@Singleton
public final class DeliveryMetrics {
    private final PrometheusMeterRegistry registry;

    public DeliveryMetrics(PrometheusMeterRegistry registry) {
        this.registry = registry;
    }

    public void record(String outcome) {
        Counter.builder("placementportal_notice_delivery_total")
                .description("Communication notice delivery outcomes")
                .tag("service", "communication-service")
                .tag("outcome", outcome)
                .register(registry)
                .increment();
    }

    public String scrape() {
        return registry.scrape();
    }
}
