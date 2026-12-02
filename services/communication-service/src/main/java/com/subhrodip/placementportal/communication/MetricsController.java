package com.subhrodip.placementportal.communication;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;

@Controller
@Secured(SecurityRule.IS_ANONYMOUS)
public final class MetricsController {
    private final DeliveryMetrics metrics;

    public MetricsController(DeliveryMetrics metrics) {
        this.metrics = metrics;
    }

    @Get("/api/v1/metrics")
    public HttpResponse<String> metrics() {
        return response();
    }

    @Get("/prometheus")
    public HttpResponse<String> prometheus() {
        return response();
    }

    private HttpResponse<String> response() {
        return HttpResponse.ok(metrics.scrape())
                .contentType("text/plain; version=0.0.4; charset=utf-8");
    }
}
