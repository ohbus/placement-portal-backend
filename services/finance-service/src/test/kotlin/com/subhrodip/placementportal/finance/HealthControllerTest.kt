package com.subhrodip.placementportal.finance

import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Test

import org.junit.jupiter.api.Assertions.assertEquals

class HealthControllerTest {
    @Test
    fun reportsServiceHealth() {
        assertArrayEquals(
            arrayOf(SecurityRule.IS_ANONYMOUS),
            HealthController::class.java.getAnnotation(Secured::class.java).value,
        )
        assertEquals("UP", HealthController().health().get("status"))
    }
}
