package com.subhrodip.placementportal.finance;

import java.math.BigDecimal;
import java.util.UUID;

public record FeeStructureView(UUID feeStructureId, UUID institutionId, UUID academicTermId,
                               String name, BigDecimal amount, boolean duplicate) {
}
