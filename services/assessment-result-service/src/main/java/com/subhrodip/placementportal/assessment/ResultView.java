package com.subhrodip.placementportal.assessment;

import java.math.BigDecimal;
import java.util.UUID;

public record ResultView(UUID resultId, UUID institutionId, UUID studentId, UUID examinationId,
                         BigDecimal mark, String grade, BigDecimal sgpa, BigDecimal cgpa,
                         int version, String state) {
}
