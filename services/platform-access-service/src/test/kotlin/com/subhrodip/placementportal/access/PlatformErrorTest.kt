package com.subhrodip.placementportal.access

import com.subhrodip.placementportal.errors.ErrorCatalog
import com.subhrodip.placementportal.errors.RetryPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class PlatformErrorTest {
    @Test
    fun aliasesRemainCatalogBacked() {
        for (error in PlatformError.entries) {
            assertTrue(ErrorCatalog.contains(error.definition()))
            assertEquals(error.definition().httpStatus(), error.status().code)
            assertEquals(error.definition().code(), error.code())
            assertEquals(error.definition().numericCode(), error.numericCode())
            assertEquals(error.definition().safeDetail(), error.detail())
            assertEquals(error.definition().retryPolicy() != RetryPolicy.NEVER, error.retryable())
        }
    }
}
