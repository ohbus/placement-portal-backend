package com.subhrodip.placementportal.assessment;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

public record MarkCommand(UUID institutionId, UUID examinationId, UUID studentId, BigDecimal mark,
                          String reason, Map<String, BigDecimal> componentMarks) {
    public MarkCommand(UUID institutionId, UUID examinationId, UUID studentId, BigDecimal mark,
                       String reason) {
        this(institutionId, examinationId, studentId, mark, reason, Map.of());
    }
}
