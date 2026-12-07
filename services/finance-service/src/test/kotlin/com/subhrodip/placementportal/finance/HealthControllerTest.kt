package com.subhrodip.placementportal.finance

import org.junit.jupiter.api.Test

import org.junit.jupiter.api.Assertions.assertEquals

class HealthControllerTest {
    @Test
    fun reportsServiceHealth() {
        assertEquals("UP", HealthController().health().get("status"))
    }
}
