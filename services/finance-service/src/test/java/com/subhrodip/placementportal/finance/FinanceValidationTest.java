package com.subhrodip.placementportal.finance;

import io.micronaut.security.authentication.Authentication;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class FinanceValidationTest {
    private static final UUID INSTITUTION = UUID.randomUUID();
    private static final UUID STUDENT = UUID.randomUUID();
    private static final UUID TERM = UUID.randomUUID();
    private static final UUID DEMAND = UUID.randomUUID();
    private static final Authentication AUTH = Authentication.build("subject",
            Map.of("iss", "https://issuer.test", "sub", "operator", "aud", "finance", "institution_id", INSTITUTION.toString(), "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", "authenticator-backed"));
    private final FinanceService service = new FinanceService(null, new FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed"), new SimpleMeterRegistry());

    @Test
    void demandValidationRejectsEachMissingField() {
        assertInvalid(() -> service.createDemand(AUTH, "valid-key", null));
        assertInvalid(() -> service.createDemand(AUTH, "valid-key", new DemandCommand(null, STUDENT, TERM,
                amount(), BigDecimal.ZERO, "2026-09-01", "reason")));
        assertInvalid(() -> service.createDemand(AUTH, "valid-key", new DemandCommand(INSTITUTION, null, TERM,
                amount(), BigDecimal.ZERO, "2026-09-01", "reason")));
        assertInvalid(() -> service.createDemand(AUTH, "valid-key", new DemandCommand(INSTITUTION, STUDENT, null,
                amount(), BigDecimal.ZERO, "2026-09-01", "reason")));
        assertInvalid(() -> service.createDemand(AUTH, "valid-key", new DemandCommand(INSTITUTION, STUDENT, TERM,
                null, BigDecimal.ZERO, "2026-09-01", "reason")));
        assertInvalid(() -> service.createDemand(AUTH, "valid-key", new DemandCommand(INSTITUTION, STUDENT, TERM,
                BigDecimal.ZERO, BigDecimal.ZERO, "2026-09-01", "reason")));
        assertInvalid(() -> service.createDemand(AUTH, "valid-key", new DemandCommand(INSTITUTION, STUDENT, TERM,
                amount(), BigDecimal.ZERO, null, "reason")));
        assertInvalid(() -> service.createDemand(AUTH, "valid-key", new DemandCommand(INSTITUTION, STUDENT, TERM,
                amount(), BigDecimal.ZERO, "", "reason")));
        assertInvalid(() -> service.createDemand(AUTH, null, new DemandCommand(INSTITUTION, STUDENT, TERM,
                amount(), BigDecimal.ZERO, "2026-09-01", "reason")));
    }

    @Test
    void feeAndInstalmentValidationRejectsEachMissingField() {
        assertInvalid(() -> service.createFeeStructure(AUTH, "valid-key", null));
        assertInvalid(() -> service.createFeeStructure(AUTH, "valid-key", new FeeStructureCommand(null, TERM,
                "fee", amount(), "reason")));
        assertInvalid(() -> service.createFeeStructure(AUTH, "valid-key", new FeeStructureCommand(INSTITUTION, null,
                "fee", amount(), "reason")));
        assertInvalid(() -> service.createFeeStructure(AUTH, "valid-key", new FeeStructureCommand(INSTITUTION, TERM,
                null, amount(), "reason")));
        assertInvalid(() -> service.createFeeStructure(AUTH, "valid-key", new FeeStructureCommand(INSTITUTION, TERM,
                "", amount(), "reason")));
        assertInvalid(() -> service.createFeeStructure(AUTH, "valid-key", new FeeStructureCommand(INSTITUTION, TERM,
                "fee", null, "reason")));
        assertInvalid(() -> service.createFeeStructure(AUTH, "valid-key", new FeeStructureCommand(INSTITUTION, TERM,
                "fee", BigDecimal.ZERO, "reason")));
        assertInvalid(() -> service.createFeeStructure(AUTH, null, new FeeStructureCommand(INSTITUTION, TERM,
                "fee", amount(), "reason")));
        assertInvalid(() -> service.createFeeStructure(AUTH, "short", new FeeStructureCommand(INSTITUTION, TERM,
                "fee", amount(), "reason")));
        assertInvalid(() -> service.createInstalment(AUTH, "valid-key", null));
        assertInvalid(() -> service.createInstalment(AUTH, "valid-key", new InstalmentCommand(null, DEMAND,
                amount(), "2026-09-01", "reason")));
        assertInvalid(() -> service.createInstalment(AUTH, "valid-key", new InstalmentCommand(INSTITUTION, null,
                amount(), "2026-09-01", "reason")));
        assertInvalid(() -> service.createInstalment(AUTH, "valid-key", new InstalmentCommand(INSTITUTION, DEMAND,
                null, "2026-09-01", "reason")));
        assertInvalid(() -> service.createInstalment(AUTH, "valid-key", new InstalmentCommand(INSTITUTION, DEMAND,
                BigDecimal.ZERO, "2026-09-01", "reason")));
        assertInvalid(() -> service.createInstalment(AUTH, "valid-key", new InstalmentCommand(INSTITUTION, DEMAND,
                amount(), null, "reason")));
        assertInvalid(() -> service.createInstalment(AUTH, "valid-key", new InstalmentCommand(INSTITUTION, DEMAND,
                amount(), "", "reason")));
        assertInvalid(() -> service.createInstalment(AUTH, null, new InstalmentCommand(INSTITUTION, DEMAND,
                amount(), "2026-09-01", "reason")));
        assertInvalid(() -> service.createInstalment(AUTH, "short", new InstalmentCommand(INSTITUTION, DEMAND,
                amount(), "2026-09-01", "reason")));
    }

    @Test
    void paymentAndCallbackValidationRejectsEachMissingField() {
        assertInvalid(() -> service.pay(AUTH, "valid-key", null));
        assertInvalid(() -> service.pay(AUTH, "valid-key", new PaymentCommand(null, DEMAND, amount(), "SUCCESS",
                "provider", "reason")));
        assertInvalid(() -> service.pay(AUTH, "valid-key", new PaymentCommand(INSTITUTION, null, amount(), "SUCCESS",
                "provider", "reason")));
        assertInvalid(() -> service.pay(AUTH, "valid-key", new PaymentCommand(INSTITUTION, DEMAND, null, "SUCCESS",
                "provider", "reason")));
        assertInvalid(() -> service.pay(AUTH, "valid-key", new PaymentCommand(INSTITUTION, DEMAND, BigDecimal.ZERO,
                "SUCCESS", "provider", "reason")));
        assertInvalid(() -> service.pay(AUTH, "valid-key", new PaymentCommand(INSTITUTION, DEMAND, amount(), "SUCCESS",
                null, "reason")));
        assertInvalid(() -> service.pay(AUTH, "valid-key", new PaymentCommand(INSTITUTION, DEMAND, amount(), "SUCCESS",
                "", "reason")));
        assertInvalid(() -> service.pay(AUTH, null, new PaymentCommand(INSTITUTION, DEMAND, amount(), "SUCCESS",
                "provider", "reason")));
        assertInvalid(() -> service.callback(AUTH, "valid-key", null));
        assertInvalid(() -> service.callback(AUTH, "valid-key", new CallbackCommand(null, DEMAND, amount(), "provider",
                "SUCCESS", "reason")));
        assertInvalid(() -> service.callback(AUTH, "valid-key", new CallbackCommand(INSTITUTION, null, amount(), "provider",
                "SUCCESS", "reason")));
        assertInvalid(() -> service.callback(AUTH, "valid-key", new CallbackCommand(INSTITUTION, DEMAND, null, "provider",
                "SUCCESS", "reason")));
        assertInvalid(() -> service.callback(AUTH, "valid-key", new CallbackCommand(INSTITUTION, DEMAND, BigDecimal.ZERO,
                "provider", "SUCCESS", "reason")));
        assertInvalid(() -> service.callback(AUTH, "valid-key", new CallbackCommand(INSTITUTION, DEMAND, amount(), null,
                "SUCCESS", "reason")));
        assertInvalid(() -> service.callback(AUTH, "valid-key", new CallbackCommand(INSTITUTION, DEMAND, amount(), "",
                "SUCCESS", "reason")));
        assertInvalid(() -> service.callback(AUTH, null, new CallbackCommand(INSTITUTION, DEMAND, amount(), "provider",
                "SUCCESS", "reason")));
        assertInvalid(() -> service.callback(AUTH, "valid-key", new CallbackCommand(INSTITUTION, DEMAND, amount(),
                "provider", "SUCCESS", "reason"), UUID.randomUUID(), null));
        assertInvalid(() -> service.callback(AUTH, "valid-key", new CallbackCommand(INSTITUTION, DEMAND, amount(),
                "provider", "SUCCESS", "reason"), null,
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"));
    }

    @Test
    void manualReceiptValidationRejectsMissingFields() {
        assertInvalid(() -> service.recordManualReceipt(AUTH, "valid-key", null));
        assertInvalid(() -> service.recordManualReceipt(AUTH, "valid-key",
                new ReceiptCommand(null, DEMAND, amount(), "reason")));
        assertInvalid(() -> service.recordManualReceipt(AUTH, "valid-key",
                new ReceiptCommand(INSTITUTION, null, amount(), "reason")));
        assertInvalid(() -> service.recordManualReceipt(AUTH, "valid-key",
                new ReceiptCommand(INSTITUTION, DEMAND, null, "reason")));
        assertInvalid(() -> service.recordManualReceipt(AUTH, "valid-key",
                new ReceiptCommand(INSTITUTION, DEMAND, BigDecimal.ZERO, "reason")));
        assertInvalid(() -> service.recordManualReceipt(AUTH, "valid-key",
                new ReceiptCommand(INSTITUTION, DEMAND, amount(), "")));
        assertInvalid(() -> service.recordManualReceipt(AUTH, "short",
                new ReceiptCommand(INSTITUTION, DEMAND, amount(), "reason")));
        assertInvalid(() -> service.recordManualReceipt(AUTH, "valid-key",
                new ReceiptCommand(INSTITUTION, DEMAND, amount(), "reason"), UUID.randomUUID(), null));
    }

    @Test
    void oversizedKeysAndPaymentMetadataFailBeforeStorage() {
        String oversizedKey = "k".repeat(129);
        assertInvalid(() -> service.createDemand(AUTH, oversizedKey, new DemandCommand(INSTITUTION, STUDENT,
                TERM, amount(), BigDecimal.ZERO, "2026-09-01", "reason")));
        assertInvalid(() -> service.createFeeStructure(AUTH, oversizedKey,
                new FeeStructureCommand(INSTITUTION, TERM, "fee", amount(), "reason")));
        assertInvalid(() -> service.createInstalment(AUTH, oversizedKey,
                new InstalmentCommand(INSTITUTION, DEMAND, amount(), "2026-09-01", "reason")));
        for (String key : new String[]{"short", oversizedKey}) {
            assertInvalid(() -> service.pay(AUTH, key,
                    new PaymentCommand(INSTITUTION, DEMAND, amount(), "SUCCESS", "provider", "reason")));
            assertInvalid(() -> service.callback(AUTH, key,
                    new CallbackCommand(INSTITUTION, DEMAND, amount(), "provider", "SUCCESS", "reason")));
        }
        for (String reason : new String[]{null, " ", "r".repeat(1025)}) {
            assertInvalid(() -> service.pay(AUTH, "valid-key",
                    new PaymentCommand(INSTITUTION, DEMAND, amount(), "SUCCESS", "provider", reason)));
            assertInvalid(() -> service.callback(AUTH, "valid-key",
                    new CallbackCommand(INSTITUTION, DEMAND, amount(), "provider", "SUCCESS", reason)));
        }
        assertInvalid(() -> service.pay(AUTH, "valid-key",
                new PaymentCommand(INSTITUTION, DEMAND, amount(), "SUCCESS", "p".repeat(257), "reason")));
        assertInvalid(() -> service.callback(AUTH, "valid-key",
                new CallbackCommand(INSTITUTION, DEMAND, amount(), "p".repeat(257), "SUCCESS", "reason")));
    }

    @Test
    void eligibilityValidationRejectsMissingAndUnboundedFields() {
        assertInvalid(() -> service.setEligibility(AUTH, "valid-key", null));
        EligibilityCommand valid = new EligibilityCommand(INSTITUTION, TERM, STUDENT, true,
                LocalDate.now(ZoneOffset.UTC).plusDays(1).toString(), "reason");
        assertInvalid(() -> service.setEligibility(AUTH, null, valid));
        assertInvalid(() -> service.setEligibility(AUTH, "short", valid));
        assertInvalid(() -> service.setEligibility(AUTH, "valid-key", new EligibilityCommand(
                null, TERM, STUDENT, true, valid.validUntil(), "reason")));
        assertInvalid(() -> service.setEligibility(AUTH, "valid-key", new EligibilityCommand(
                INSTITUTION, null, STUDENT, true, valid.validUntil(), "reason")));
        assertInvalid(() -> service.setEligibility(AUTH, "valid-key", new EligibilityCommand(
                INSTITUTION, TERM, null, true, valid.validUntil(), "reason")));
        assertInvalid(() -> service.setEligibility(AUTH, "valid-key", new EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, null, "reason")));
        assertInvalid(() -> service.setEligibility(AUTH, "valid-key", new EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, "", "reason")));
        assertInvalid(() -> service.setEligibility(AUTH, "valid-key", new EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, "not-a-date", "reason")));
        assertInvalid(() -> service.setEligibility(AUTH, "valid-key", new EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, LocalDate.now(ZoneOffset.UTC).toString(), "reason")));
        assertInvalid(() -> service.setEligibility(AUTH, "valid-key", new EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, LocalDate.now(ZoneOffset.UTC).plusYears(1).plusDays(1).toString(), "reason")));
        assertInvalid(() -> service.setEligibility(AUTH, "valid-key", new EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, valid.validUntil(), "")));
        assertInvalid(() -> service.setEligibility(AUTH, "valid-key", new EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, valid.validUntil(), "r".repeat(1025))));
    }

    private static BigDecimal amount() {
        return new BigDecimal("10.00");
    }

    private static void assertInvalid(Runnable action) {
        assertEquals(FinanceError.INVALID_REQUEST, assertThrows(FinanceException.class, action::run).error());
    }
}
