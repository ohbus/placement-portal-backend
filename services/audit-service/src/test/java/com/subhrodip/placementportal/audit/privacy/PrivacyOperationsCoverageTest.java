package com.subhrodip.placementportal.audit.privacy;

import org.junit.jupiter.api.Test;

final class PrivacyOperationsCoverageTest {
    @Test
    void executablePrivacySelfCheckRunsUnderJacoco() {
        PrivacyOperationsSelfTest.main(new String[0]);
    }
}
