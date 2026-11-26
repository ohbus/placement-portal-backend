package com.subhrodip.placementportal.access;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertNotNull;

class InstitutionControllerBindingTest {
    @Test
    void bindsMissingCursorAsOptionalForInstitutionCollection() throws NoSuchMethodException {
        Method list = InstitutionController.class.getDeclaredMethod(
                "list", Authentication.class, String.class, String.class, String.class, Integer.class, String.class);

        assertNotNull(list.getParameters()[5].getAnnotation(QueryValue.class));
        assertNotNull(list.getParameters()[5].getAnnotation(Nullable.class));
    }
}
