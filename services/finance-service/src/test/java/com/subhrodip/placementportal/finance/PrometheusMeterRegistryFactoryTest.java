package com.subhrodip.placementportal.finance;

import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;

class PrometheusMeterRegistryFactoryTest {
    @Test
    void createsPrometheusRegistryForFinanceMetrics() {
        PrometheusMeterRegistry registry = new PrometheusMeterRegistryFactory().prometheusMeterRegistry();
        registry.counter("finance.test").increment();
        assertNotNull(registry.find("finance.test").meter());
    }
}
