package com.subhrodip.placementportal.finance

import io.micronaut.security.authentication.Authentication
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.postgresql.ds.PGSimpleDataSource
import org.junit.jupiter.api.Test

import java.math.BigDecimal
import java.util.UUID
import java.time.LocalDate
import java.time.ZoneOffset

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows

class FinanceValidationTest {
    private val INSTITUTION = UUID.randomUUID()
    private val STUDENT = UUID.randomUUID()
    private val TERM = UUID.randomUUID()
    private val DEMAND = UUID.randomUUID()
    private val AUTH = Authentication.build("subject",
            mapOf("iss" to "https://issuer.test", "sub" to "operator", "aud" to "finance", "institution_id" to INSTITUTION.toString(), "mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "authenticator-backed"))
    private val service = FinanceService(PGSimpleDataSource(), FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed"), SimpleMeterRegistry())

    @Test
    fun demandValidationRejectsEachMissingField() {
        assertInvalid({ service.createDemand(AUTH, "valid-key", null) })
        assertInvalid({ service.createDemand(AUTH, "valid-key", DemandCommand(null, STUDENT, TERM,
                amount(), BigDecimal.ZERO, "2026-09-01", "reason")) })
        assertInvalid({ service.createDemand(AUTH, "valid-key", DemandCommand(INSTITUTION, null, TERM,
                amount(), BigDecimal.ZERO, "2026-09-01", "reason")) })
        assertInvalid({ service.createDemand(AUTH, "valid-key", DemandCommand(INSTITUTION, STUDENT, null,
                amount(), BigDecimal.ZERO, "2026-09-01", "reason")) })
        assertInvalid({ service.createDemand(AUTH, "valid-key", DemandCommand(INSTITUTION, STUDENT, TERM,
                null, BigDecimal.ZERO, "2026-09-01", "reason")) })
        assertInvalid({ service.createDemand(AUTH, "valid-key", DemandCommand(INSTITUTION, STUDENT, TERM,
                BigDecimal.ZERO, BigDecimal.ZERO, "2026-09-01", "reason")) })
        assertInvalid({ service.createDemand(AUTH, "valid-key", DemandCommand(INSTITUTION, STUDENT, TERM,
                amount(), BigDecimal.ZERO, null, "reason")) })
        assertInvalid({ service.createDemand(AUTH, "valid-key", DemandCommand(INSTITUTION, STUDENT, TERM,
                amount(), BigDecimal.ZERO, "", "reason")) })
        assertInvalid({ service.createDemand(AUTH, null, DemandCommand(INSTITUTION, STUDENT, TERM,
                amount(), BigDecimal.ZERO, "2026-09-01", "reason")) })
    }

    @Test
    fun feeAndInstalmentValidationRejectsEachMissingField() {
        assertInvalid({ service.createFeeStructure(AUTH, "valid-key", null) })
        assertInvalid({ service.createFeeStructure(AUTH, "valid-key", FeeStructureCommand(null, TERM,
                "fee", amount(), "reason")) })
        assertInvalid({ service.createFeeStructure(AUTH, "valid-key", FeeStructureCommand(INSTITUTION, null,
                "fee", amount(), "reason")) })
        assertInvalid({ service.createFeeStructure(AUTH, "valid-key", FeeStructureCommand(INSTITUTION, TERM,
                null, amount(), "reason")) })
        assertInvalid({ service.createFeeStructure(AUTH, "valid-key", FeeStructureCommand(INSTITUTION, TERM,
                "", amount(), "reason")) })
        assertInvalid({ service.createFeeStructure(AUTH, "valid-key", FeeStructureCommand(INSTITUTION, TERM,
                "fee", null, "reason")) })
        assertInvalid({ service.createFeeStructure(AUTH, "valid-key", FeeStructureCommand(INSTITUTION, TERM,
                "fee", BigDecimal.ZERO, "reason")) })
        assertInvalid({ service.createFeeStructure(AUTH, null, FeeStructureCommand(INSTITUTION, TERM,
                "fee", amount(), "reason")) })
        assertInvalid({ service.createFeeStructure(AUTH, "short", FeeStructureCommand(INSTITUTION, TERM,
                "fee", amount(), "reason")) })
        assertInvalid({ service.createInstalment(AUTH, "valid-key", null) })
        assertInvalid({ service.createInstalment(AUTH, "valid-key", InstalmentCommand(null, DEMAND,
                amount(), "2026-09-01", "reason")) })
        assertInvalid({ service.createInstalment(AUTH, "valid-key", InstalmentCommand(INSTITUTION, null,
                amount(), "2026-09-01", "reason")) })
        assertInvalid({ service.createInstalment(AUTH, "valid-key", InstalmentCommand(INSTITUTION, DEMAND,
                null, "2026-09-01", "reason")) })
        assertInvalid({ service.createInstalment(AUTH, "valid-key", InstalmentCommand(INSTITUTION, DEMAND,
                BigDecimal.ZERO, "2026-09-01", "reason")) })
        assertInvalid({ service.createInstalment(AUTH, "valid-key", InstalmentCommand(INSTITUTION, DEMAND,
                amount(), null, "reason")) })
        assertInvalid({ service.createInstalment(AUTH, "valid-key", InstalmentCommand(INSTITUTION, DEMAND,
                amount(), "", "reason")) })
        assertInvalid({ service.createInstalment(AUTH, null, InstalmentCommand(INSTITUTION, DEMAND,
                amount(), "2026-09-01", "reason")) })
        assertInvalid({ service.createInstalment(AUTH, "short", InstalmentCommand(INSTITUTION, DEMAND,
                amount(), "2026-09-01", "reason")) })
    }

    @Test
    fun paymentAndCallbackValidationRejectsEachMissingField() {
        assertInvalid({ service.pay(AUTH, "valid-key", null) })
        assertInvalid({ service.pay(AUTH, "valid-key", PaymentCommand(null, DEMAND, amount(), "SUCCESS",
                "provider", "reason")) })
        assertInvalid({ service.pay(AUTH, "valid-key", PaymentCommand(INSTITUTION, null, amount(), "SUCCESS",
                "provider", "reason")) })
        assertInvalid({ service.pay(AUTH, "valid-key", PaymentCommand(INSTITUTION, DEMAND, null, "SUCCESS",
                "provider", "reason")) })
        assertInvalid({ service.pay(AUTH, "valid-key", PaymentCommand(INSTITUTION, DEMAND, BigDecimal.ZERO,
                "SUCCESS", "provider", "reason")) })
        assertInvalid({ service.pay(AUTH, "valid-key", PaymentCommand(INSTITUTION, DEMAND, amount(), "SUCCESS",
                null, "reason")) })
        assertInvalid({ service.pay(AUTH, "valid-key", PaymentCommand(INSTITUTION, DEMAND, amount(), "SUCCESS",
                "", "reason")) })
        assertInvalid({ service.pay(AUTH, null, PaymentCommand(INSTITUTION, DEMAND, amount(), "SUCCESS",
                "provider", "reason")) })
        assertInvalid({ service.callback(AUTH, "valid-key", null) })
        assertInvalid({ service.callback(AUTH, "valid-key", CallbackCommand(null, DEMAND, amount(), "provider",
                "SUCCESS", "reason")) })
        assertInvalid({ service.callback(AUTH, "valid-key", CallbackCommand(INSTITUTION, null, amount(), "provider",
                "SUCCESS", "reason")) })
        assertInvalid({ service.callback(AUTH, "valid-key", CallbackCommand(INSTITUTION, DEMAND, null, "provider",
                "SUCCESS", "reason")) })
        assertInvalid({ service.callback(AUTH, "valid-key", CallbackCommand(INSTITUTION, DEMAND, BigDecimal.ZERO,
                "provider", "SUCCESS", "reason")) })
        assertInvalid({ service.callback(AUTH, "valid-key", CallbackCommand(INSTITUTION, DEMAND, amount(), null,
                "SUCCESS", "reason")) })
        assertInvalid({ service.callback(AUTH, "valid-key", CallbackCommand(INSTITUTION, DEMAND, amount(), "",
                "SUCCESS", "reason")) })
        assertInvalid({ service.callback(AUTH, null, CallbackCommand(INSTITUTION, DEMAND, amount(), "provider",
                "SUCCESS", "reason")) })
        assertInvalid({ service.callback(AUTH, "valid-key", CallbackCommand(INSTITUTION, DEMAND, amount(),
                "provider", "SUCCESS", "reason"), UUID.randomUUID(), null) })
        assertInvalid({ service.callback(AUTH, "valid-key", CallbackCommand(INSTITUTION, DEMAND, amount(),
                "provider", "SUCCESS", "reason"), null,
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01") })
    }

    @Test
    fun manualReceiptValidationRejectsMissingFields() {
        assertInvalid({ service.recordManualReceipt(AUTH, "valid-key", null) })
        assertInvalid({ service.recordManualReceipt(AUTH, "valid-key",
                ReceiptCommand(null, DEMAND, amount(), "reason")) })
        assertInvalid({ service.recordManualReceipt(AUTH, "valid-key",
                ReceiptCommand(INSTITUTION, null, amount(), "reason")) })
        assertInvalid({ service.recordManualReceipt(AUTH, "valid-key",
                ReceiptCommand(INSTITUTION, DEMAND, null, "reason")) })
        assertInvalid({ service.recordManualReceipt(AUTH, "valid-key",
                ReceiptCommand(INSTITUTION, DEMAND, BigDecimal.ZERO, "reason")) })
        assertInvalid({ service.recordManualReceipt(AUTH, "valid-key",
                ReceiptCommand(INSTITUTION, DEMAND, amount(), "")) })
        assertInvalid({ service.recordManualReceipt(AUTH, "short",
                ReceiptCommand(INSTITUTION, DEMAND, amount(), "reason")) })
        assertInvalid({ service.recordManualReceipt(AUTH, "valid-key",
                ReceiptCommand(INSTITUTION, DEMAND, amount(), "reason"), UUID.randomUUID(), null) })
    }

    @Test
    fun oversizedKeysAndPaymentMetadataFailBeforeStorage() {
        val oversizedKey = "k".repeat(129)
        assertInvalid({ service.createDemand(AUTH, oversizedKey, DemandCommand(INSTITUTION, STUDENT,
                TERM, amount(), BigDecimal.ZERO, "2026-09-01", "reason")) })
        assertInvalid({ service.createFeeStructure(AUTH, oversizedKey,
                FeeStructureCommand(INSTITUTION, TERM, "fee", amount(), "reason")) })
        assertInvalid({ service.createInstalment(AUTH, oversizedKey,
                InstalmentCommand(INSTITUTION, DEMAND, amount(), "2026-09-01", "reason")) })
        for (key in listOf("short", oversizedKey)) {
            assertInvalid({ service.pay(AUTH, key,
                    PaymentCommand(INSTITUTION, DEMAND, amount(), "SUCCESS", "provider", "reason")) })
            assertInvalid({ service.callback(AUTH, key,
                    CallbackCommand(INSTITUTION, DEMAND, amount(), "provider", "SUCCESS", "reason")) })
        }
        for (reason in listOf(null, " ", "r".repeat(1025))) {
            assertInvalid({ service.pay(AUTH, "valid-key",
                    PaymentCommand(INSTITUTION, DEMAND, amount(), "SUCCESS", "provider", reason)) })
            assertInvalid({ service.callback(AUTH, "valid-key",
                    CallbackCommand(INSTITUTION, DEMAND, amount(), "provider", "SUCCESS", reason)) })
        }
        assertInvalid({ service.pay(AUTH, "valid-key",
                PaymentCommand(INSTITUTION, DEMAND, amount(), "SUCCESS", "p".repeat(257), "reason")) })
        assertInvalid({ service.callback(AUTH, "valid-key",
                CallbackCommand(INSTITUTION, DEMAND, amount(), "p".repeat(257), "SUCCESS", "reason")) })
        assertInvalid({ service.createFeeStructure(AUTH, "valid-key",
                FeeStructureCommand(INSTITUTION, TERM, "n".repeat(129), amount(), "reason")) })
        val oversizedReason = "r".repeat(1025)
        assertInvalid({ service.createFeeStructure(AUTH, "valid-key",
                FeeStructureCommand(INSTITUTION, TERM, "fee", amount(), oversizedReason)) })
        assertInvalid({ service.createDemand(AUTH, "valid-key",
                DemandCommand(INSTITUTION, STUDENT, TERM, amount(), BigDecimal.ZERO, "2026-09-01", oversizedReason)) })
        assertInvalid({ service.createInstalment(AUTH, "valid-key",
                InstalmentCommand(INSTITUTION, DEMAND, amount(), "2026-09-01", oversizedReason)) })
        assertInvalid({ service.replayOutbox(AUTH, INSTITUTION, UUID.randomUUID(), oversizedReason) })
    }

    @Test
    fun eligibilityValidationRejectsMissingAndUnboundedFields() {
        assertInvalid({ service.setEligibility(AUTH, "valid-key", null) })
        val valid = EligibilityCommand(INSTITUTION, TERM, STUDENT, true,
                LocalDate.now(ZoneOffset.UTC).plusDays(1).toString(), "reason")
        assertInvalid({ service.setEligibility(AUTH, null, valid) })
        assertInvalid({ service.setEligibility(AUTH, "short", valid) })
        assertInvalid({ service.setEligibility(AUTH, "valid-key", EligibilityCommand(
                null, TERM, STUDENT, true, valid.validUntil, "reason")) })
        assertInvalid({ service.setEligibility(AUTH, "valid-key", EligibilityCommand(
                INSTITUTION, null, STUDENT, true, valid.validUntil, "reason")) })
        assertInvalid({ service.setEligibility(AUTH, "valid-key", EligibilityCommand(
                INSTITUTION, TERM, null, true, valid.validUntil, "reason")) })
        assertInvalid({ service.setEligibility(AUTH, "valid-key", EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, null, "reason")) })
        assertInvalid({ service.setEligibility(AUTH, "valid-key", EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, "", "reason")) })
        assertInvalid({ service.setEligibility(AUTH, "valid-key", EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, "not-a-date", "reason")) })
        assertInvalid({ service.setEligibility(AUTH, "valid-key", EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, LocalDate.now(ZoneOffset.UTC).toString(), "reason")) })
        assertInvalid({ service.setEligibility(AUTH, "valid-key", EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, LocalDate.now(ZoneOffset.UTC).plusYears(1).plusDays(1).toString(), "reason")) })
        assertInvalid({ service.setEligibility(AUTH, "valid-key", EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, valid.validUntil, "")) })
        assertInvalid({ service.setEligibility(AUTH, "valid-key", EligibilityCommand(
                INSTITUTION, TERM, STUDENT, true, valid.validUntil, "r".repeat(1025))) })
    }

    private fun amount(): BigDecimal {
        return BigDecimal("10.00")
    }

    private fun assertInvalid(action: Runnable) {
        assertEquals(FinanceError.INVALID_REQUEST, assertThrows(FinanceException::class.java, { action.run() }).error())
    }
}
