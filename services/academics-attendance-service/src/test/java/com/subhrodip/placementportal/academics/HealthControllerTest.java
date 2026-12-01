package com.subhrodip.placementportal.academics;

import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class HealthControllerTest {
    @Test
    void exposesAnonymousComposeHealthOutsideAcademicAuthorization() throws NoSuchMethodException {
        Method health = HealthController.class.getMethod("health");
        assertEquals("/api/v1", HealthController.class.getAnnotation(Controller.class).value());
        assertEquals("/health", health.getAnnotation(Get.class).value());
        assertArrayEquals(new String[]{SecurityRule.IS_ANONYMOUS},
                HealthController.class.getAnnotation(Secured.class).value());
        assertArrayEquals(new String[]{SecurityRule.IS_ANONYMOUS}, health.getAnnotation(Secured.class).value());
        assertEquals(Map.of("status", "UP"), new HealthController().health());
    }
}
