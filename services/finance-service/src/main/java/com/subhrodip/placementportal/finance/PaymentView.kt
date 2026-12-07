package com.subhrodip.placementportal.finance;

import java.math.BigDecimal;
import java.util.UUID;

public record PaymentView(UUID paymentId, UUID demandId, UUID institutionId, BigDecimal amount,
                          String providerReference, String status, boolean duplicate) {
}
