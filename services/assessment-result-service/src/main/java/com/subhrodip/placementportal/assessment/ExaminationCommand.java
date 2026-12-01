package com.subhrodip.placementportal.assessment;

import java.time.Instant;
import java.util.UUID;

public record ExaminationCommand(UUID institutionId, UUID schemeId, UUID courseId, UUID termId,
                                 Instant startsAt, String reason) {
}
