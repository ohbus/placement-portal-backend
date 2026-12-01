package com.subhrodip.placementportal.finance;

import java.math.BigDecimal;
import java.util.UUID;

public record PaymentCommand(UUID institutionId, UUID demandId, BigDecimal amount,
                             String outcome, String providerReference, String reason) {
}
