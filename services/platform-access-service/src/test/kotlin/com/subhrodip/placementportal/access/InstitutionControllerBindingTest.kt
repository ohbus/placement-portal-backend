package com.subhrodip.placementportal.access

import io.micronaut.core.annotation.Nullable
import io.micronaut.http.annotation.QueryValue
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

internal class InstitutionControllerBindingTest {
    @Test
    fun bindsMissingCursorAsOptionalForInstitutionCollection() {
        val list = InstitutionController::class.java.getDeclaredMethod(
            "list",
            Authentication::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            Int::class.javaObjectType,
            String::class.java
        )

        assertNotNull(list.parameters[5].getAnnotation(QueryValue::class.java))
        assertNotNull(list.parameters[5].getAnnotation(Nullable::class.java))
    }
}
