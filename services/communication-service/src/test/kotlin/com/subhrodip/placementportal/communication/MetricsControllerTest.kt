package com.subhrodip.placementportal.communication

import io.micronaut.http.HttpStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class MetricsControllerTest {
    @Test
    fun exposesDeliveryCountersWithoutAuthentication() {
        val registry = PrometheusMeterRegistryFactory().prometheusMeterRegistry()
        val metrics = DeliveryMetrics(registry)
        metrics.record("sent")
        val controller = MetricsController(metrics)

        assertEquals(HttpStatus.OK, controller.metrics().status)
        val scrape = controller.metrics().body()!!
        assertTrue(scrape.contains("placementportal_notice_delivery_total"))
        assertTrue(scrape.contains("service=\"communication-service\""))
        assertTrue(scrape.contains("outcome=\"sent\""))
        assertTrue(
            !scrape.contains("email") && !scrape.contains("phone") &&
                !scrape.contains("recipient") && !scrape.contains("institution_id")
        )
        assertEquals(HttpStatus.OK, controller.prometheus().status)
    }
}
