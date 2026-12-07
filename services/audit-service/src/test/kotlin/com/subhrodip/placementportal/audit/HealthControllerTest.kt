package com.subhrodip.placementportal.audit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

internal class HealthControllerTest {
    @Test
    fun reportsReadyStatus() {
        assertEquals("UP", HealthController().health()["status"])
    }
}
