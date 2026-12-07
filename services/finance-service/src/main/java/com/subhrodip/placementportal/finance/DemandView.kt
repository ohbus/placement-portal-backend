package com.subhrodip.placementportal.finance;

import java.math.BigDecimal;
import java.util.UUID;

public record DemandView(UUID demandId, UUID institutionId, UUID studentId, UUID academicTermId,
                         BigDecimal amount, BigDecimal concession, BigDecimal outstanding,
                         String dueDate, String status, boolean duplicate) {
}
