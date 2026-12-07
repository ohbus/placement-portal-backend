package com.subhrodip.placementportal.admissions

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HealthControllerTest {
    @Test
    fun exposesAnonymousHealthStatus() {
        assertEquals("UP", HealthController().health()["status"])
    }
}
