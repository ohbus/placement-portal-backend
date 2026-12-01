package com.subhrodip.placementportal.assessment;

import java.math.BigDecimal;
import java.util.UUID;

public record AssessmentSchemeCommand(UUID institutionId, String name, BigDecimal passMark,
                                      BigDecimal maxMark, String reason) {
}
