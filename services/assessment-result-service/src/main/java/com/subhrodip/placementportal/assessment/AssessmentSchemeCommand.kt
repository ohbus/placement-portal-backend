package com.subhrodip.placementportal.assessment;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record AssessmentSchemeCommand(UUID institutionId, String name, BigDecimal passMark,
                                      BigDecimal maxMark, String reason,
                                      List<ComponentWeight> components) {
    public AssessmentSchemeCommand(UUID institutionId, String name, BigDecimal passMark,
                                   BigDecimal maxMark, String reason) {
        this(institutionId, name, passMark, maxMark, reason, List.of());
    }
}
