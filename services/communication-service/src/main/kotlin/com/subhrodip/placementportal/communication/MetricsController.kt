package com.subhrodip.placementportal.communication

import io.micronaut.http.HttpResponse
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule

@Controller
@Secured(SecurityRule.IS_ANONYMOUS)
class MetricsController(private val metrics: DeliveryMetrics) {
    @Get("/api/v1/metrics")
    fun metrics(): HttpResponse<String> = response()

    @Get("/prometheus")
    fun prometheus(): HttpResponse<String> = response()

    private fun response(): HttpResponse<String> = HttpResponse.ok(metrics.scrape())
        .contentType("text/plain; version=0.0.4; charset=utf-8")
}
