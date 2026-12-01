package com.subhrodip.placementportal.admissions;

import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;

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
