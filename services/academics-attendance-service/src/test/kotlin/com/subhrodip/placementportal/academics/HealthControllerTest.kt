package com.subhrodip.placementportal.academics

import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HealthControllerTest {
    @Test
    fun exposesAnonymousComposeHealthOutsideAcademicAuthorization() {
        val health = HealthController::class.java.getMethod("health")
        assertEquals("/api/v1", HealthController::class.java.getAnnotation(Controller::class.java).value)
        assertEquals("/health", health.getAnnotation(Get::class.java).value)
        assertArrayEquals(arrayOf(SecurityRule.IS_ANONYMOUS), HealthController::class.java.getAnnotation(Secured::class.java).value)
        assertArrayEquals(arrayOf(SecurityRule.IS_ANONYMOUS), health.getAnnotation(Secured::class.java).value)
        assertEquals(mapOf("status" to "UP"), HealthController().health())
    }
}
