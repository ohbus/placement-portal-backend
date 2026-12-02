package com.subhrodip.placementportal.communication;

import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import io.micronaut.http.HttpStatus;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MetricsControllerTest {
    @Test
    void exposesDeliveryCountersWithoutAuthentication() {
        DeliveryMetrics metrics = new DeliveryMetrics(new PrometheusMeterRegistry(PrometheusConfig.DEFAULT));
        metrics.record("sent");
        MetricsController controller = new MetricsController(metrics);

        assertEquals(HttpStatus.OK, controller.metrics().getStatus());
        assertTrue(controller.metrics().body().contains("placementportal_notice_delivery_total"));
        String scrape = controller.metrics().body();
        assertTrue(scrape.contains("service=\"communication-service\""));
        assertTrue(scrape.contains("outcome=\"sent\""));
        assertTrue(!scrape.contains("email") && !scrape.contains("phone")
                && !scrape.contains("recipient") && !scrape.contains("institution_id"));
        assertEquals(HttpStatus.OK, controller.prometheus().getStatus());
    }
}
