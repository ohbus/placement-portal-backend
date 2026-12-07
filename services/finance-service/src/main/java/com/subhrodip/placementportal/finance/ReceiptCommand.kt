package com.subhrodip.placementportal.finance;

import java.math.BigDecimal;
import java.util.UUID;

public record ReceiptCommand(UUID institutionId, UUID demandId, BigDecimal amount, String reason) {
}
