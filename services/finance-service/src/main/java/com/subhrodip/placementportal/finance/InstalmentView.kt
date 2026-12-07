package com.subhrodip.placementportal.finance;

import java.math.BigDecimal;
import java.util.UUID;

public record InstalmentView(UUID instalmentId, UUID institutionId, UUID demandId,
                             BigDecimal amount, String dueDate, String status, boolean duplicate) {
}
