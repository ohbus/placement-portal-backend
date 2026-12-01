package com.subhrodip.placementportal.gateway;

import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;

import java.util.Map;

@Controller("/api/v1")
@Secured(SecurityRule.IS_ANONYMOUS)
public final class HealthController {
    private final OperationalReadiness readiness;

    public HealthController(OperationalReadiness readiness) {
        this.readiness = readiness;
    }

    @Get("/health")
    @Secured(SecurityRule.IS_ANONYMOUS)
    public Map<String, String> health() {
        return Map.of("status", "UP");
    }

    @Get("/liveness")
    @Secured(SecurityRule.IS_ANONYMOUS)
    public Map<String, String> liveness() {
        return Map.of("status", "UP", "probe", "liveness");
    }

    @ExecuteOn(TaskExecutors.BLOCKING)
    @Get("/readiness")
    @Secured(SecurityRule.IS_ANONYMOUS)
    public HttpResponse<Map<String, Object>> readiness() {
        if (readiness.dependenciesReady()) {
            return HttpResponse.ok(Map.of("status", "UP", "probe", "readiness"));
        }
        return HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("status", "DOWN", "probe", "readiness"));
    }
}
