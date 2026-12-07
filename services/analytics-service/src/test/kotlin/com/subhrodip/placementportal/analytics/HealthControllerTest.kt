package com.subhrodip.placementportal.analytics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

internal class HealthControllerTest {
    @Test
    fun reportsUp() {
        assertEquals("UP", HealthController().health()["status"])
    }
}
