package com.subhrodip.placementportal.admissions

import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule

@Controller("/api/v1")
@Secured(SecurityRule.IS_ANONYMOUS)
class HealthController {
    @Get("/health")
    @Secured(SecurityRule.IS_ANONYMOUS)
    fun health(): Map<String, String> = mapOf("status" to "UP")
}
