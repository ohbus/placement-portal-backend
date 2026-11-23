package com.subhrodip.placementportal.gateway;

import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.security.annotation.Secured;

import java.util.Map;

@Controller("/api/v1")
@Secured(SecurityRule.IS_ANONYMOUS)
public final class HealthController {
    @Get("/health")
    @Secured(SecurityRule.IS_ANONYMOUS)
    public Map<String, String> health() {
        return Map.of("status", "UP");
    }
}
