package com.subhrodip.placementportal.gateway

import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn

@Controller("/api/v1")
@Secured(SecurityRule.IS_ANONYMOUS)
class HealthController(private val readiness: OperationalReadiness) {
    @Get("/health")
    @Secured(SecurityRule.IS_ANONYMOUS)
    fun health(): Map<String, String> = mapOf("status" to "UP")

    @Get("/liveness")
    @Secured(SecurityRule.IS_ANONYMOUS)
    fun liveness(): Map<String, String> = mapOf("status" to "UP", "probe" to "liveness")

    @ExecuteOn(TaskExecutors.BLOCKING)
    @Get("/readiness")
    @Secured(SecurityRule.IS_ANONYMOUS)
    fun readiness(): HttpResponse<Map<String, Any>> = if (readiness.dependenciesReady()) {
        HttpResponse.ok(mapOf("status" to "UP", "probe" to "readiness"))
    } else {
        HttpResponse.status<Map<String, Any>>(HttpStatus.SERVICE_UNAVAILABLE)
            .body(mapOf("status" to "DOWN", "probe" to "readiness"))
    }
}
