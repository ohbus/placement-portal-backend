package com.subhrodip.placementportal.admissions;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HealthControllerTest {
    @Test
    void exposesAnonymousHealthStatus() {
        assertEquals("UP", new HealthController().health().get("status"));
    }
}
