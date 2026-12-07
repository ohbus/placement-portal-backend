package com.subhrodip.placementportal.finance

import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get

@Controller("/api/v1")
class HealthController {
    @Get("/health")
    fun health(): Map<String, String> = mapOf("status" to "UP")
}
