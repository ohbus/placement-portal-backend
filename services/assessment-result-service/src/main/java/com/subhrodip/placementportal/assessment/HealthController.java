package com.subhrodip.placementportal.assessment;

import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;

import java.util.Map;

@Controller("/api/v1")
public final class HealthController {
    @Get("/health")
    public Map<String, String> health() {
        return Map.of("status", "UP");
    }
}
