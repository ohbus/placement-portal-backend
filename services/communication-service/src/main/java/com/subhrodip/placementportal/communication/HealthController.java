package com.subhrodip.placementportal.communication;

import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;

import java.util.Map;

@Controller("/api/v1")
@Secured(SecurityRule.IS_ANONYMOUS)
public final class HealthController {
    @Get("/health")
    public Map<String, String> health() {
        return Map.of("status", "UP");
    }
}
