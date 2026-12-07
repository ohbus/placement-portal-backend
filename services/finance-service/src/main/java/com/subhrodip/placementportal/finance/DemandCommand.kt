package com.subhrodip.placementportal.finance;

import java.math.BigDecimal;
import java.util.UUID;

public record DemandCommand(UUID institutionId, UUID studentId, UUID academicTermId,
                            BigDecimal amount, BigDecimal concession, String dueDate,
                            String reason) {
}
