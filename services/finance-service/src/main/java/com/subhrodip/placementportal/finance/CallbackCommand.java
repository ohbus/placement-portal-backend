package com.subhrodip.placementportal.finance;

import java.math.BigDecimal;
import java.util.UUID;

public record CallbackCommand(UUID institutionId, UUID demandId, BigDecimal amount,
                              String providerReference, String outcome, String reason) {
}
