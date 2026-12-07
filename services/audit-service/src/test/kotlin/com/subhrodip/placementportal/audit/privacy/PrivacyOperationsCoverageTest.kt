package com.subhrodip.placementportal.audit.privacy

import org.junit.jupiter.api.Test

internal class PrivacyOperationsCoverageTest {
    @Test
    fun executablePrivacySelfCheckRunsUnderJacoco() {
        PrivacyOperationsSelfTest.main(emptyArray())
    }
}
