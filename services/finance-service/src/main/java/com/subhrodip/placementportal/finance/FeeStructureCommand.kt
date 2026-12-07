package com.subhrodip.placementportal.finance;

import java.math.BigDecimal;
import java.util.UUID;

public record FeeStructureCommand(UUID institutionId, UUID academicTermId, String name,
                                  BigDecimal amount, String reason) {
}
