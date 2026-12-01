package com.subhrodip.placementportal.assessment;

import java.math.BigDecimal;
import java.util.UUID;

public record MarkCommand(UUID institutionId, UUID examinationId, UUID studentId, BigDecimal mark,
                          String reason) {
}
