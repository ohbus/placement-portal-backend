package com.subhrodip.placementportal.finance;

import java.util.UUID;

public record EligibilityCommand(UUID institutionId, UUID academicTermId, UUID studentId,
                                 boolean eligible, String validUntil, String reason) {
}
