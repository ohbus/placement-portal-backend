package com.subhrodip.placementportal.finance

import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.containers.PostgreSQLContainer

import javax.sql.DataSource
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue

class FinanceServiceIntegrationTest {
    private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101")
    private val STUDENT = UUID.fromString("00000000-0000-0000-0000-000000000201")
    private val TERM = UUID.fromString("00000000-0000-0000-0000-000000000301")
    private val DEMAND = UUID.fromString("00000000-0000-0000-0000-000000000401")
    private lateinit var postgres: PostgreSQLContainer<*>
    private lateinit var dataSource: DataSource
    private lateinit var service: FinanceService
    private lateinit var metrics: SimpleMeterRegistry

    @BeforeEach
    fun startDatabase() {
        postgres = PostgreSQLContainer<Nothing>("postgres:16-alpine")
        postgres.start()
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate()
        val pg = PGSimpleDataSource()
        pg.setURL(postgres.getJdbcUrl())
        pg.setUser(postgres.getUsername())
        pg.setPassword(postgres.getPassword())
        dataSource = pg
        metrics = SimpleMeterRegistry()
        service = FinanceService(dataSource, FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed"), metrics)
        dataSource.connection.use { c ->
c.createStatement().use { s ->
s.executeUpdate("insert into finance_student_eligibility values ('" + INSTITUTION + "','" + TERM + "','" + STUDENT + "',true,now()+interval '1 day')")
}
}
        service.createFeeStructure(operator(), "default-fee-key", FeeStructureCommand(INSTITUTION, TERM,
                "Tuition", BigDecimal("100.00"), "fixture setup"))
    }

    @AfterEach
    fun stopDatabase() {
        if (::postgres.isInitialized) {
            postgres.stop()
        }
    }

    @Test
    fun demandIsScopedAndIdempotent() {
        val command = demand("2026-09-01", BigDecimal("10.00"))
        val first = service.createDemand(operator(), "demand-key-1", command)
        val duplicate = service.createDemand(operator(), "demand-key-1", command)

        assertFalse(first.duplicate)
        assertTrue(duplicate.duplicate)
        assertEquals(BigDecimal("90.00"), duplicate.outstanding)
        assertThrows(FinanceException::class.java, { service.createDemand(operator(), "demand-key-1",
                DemandCommand(INSTITUTION, STUDENT, TERM, BigDecimal("99.00"), BigDecimal.ZERO,
                        "2026-09-01", "changed")) })
        assertThrows(FinanceException::class.java, { service.createDemand(operator(), "demand-key-2",
                DemandCommand(INSTITUTION, STUDENT, TERM, BigDecimal("10.00"), BigDecimal("11.00"),
                        "2026-09-01", "invalid")) })

        dataSource.connection.use { connection ->
connection.createStatement().use { statement ->
statement.executeQuery("select count(*) from finance_audit").use { rows ->
assertTrue(rows.next())
            assertEquals(2, rows.getInt(1))
}
}
}
    }

    @Test
    fun eligibilityProjectionIsInstitutionScopedAndIdempotent() {
        val validUntil = LocalDate.now(ZoneOffset.UTC).plusDays(180)
        val command = EligibilityCommand(INSTITUTION, TERM, STUDENT, true, validUntil.toString(), "academic approval")
        assertEquals("APPLIED", service.setEligibility(operator(), "eligibility-key-1", command).get("status"))
        assertEquals("DUPLICATE", service.setEligibility(operator(), "eligibility-key-1", command).get("status"))
        assertThrows(FinanceException::class.java, { service.setEligibility(operator(), "eligibility-key-1",
                EligibilityCommand(INSTITUTION, TERM, STUDENT, false, "2030-01-01", "changed")) })
        dataSource.connection.use { connection ->
connection.prepareStatement("select eligible, valid_until from finance_student_eligibility where institution_id=? and academic_term_id=? and student_id=?").use { statement ->
statement.setObject(1, INSTITUTION)
            statement.setObject(2, TERM)
            statement.setObject(3, STUDENT)
            statement.executeQuery().use { rows ->
assertTrue(rows.next())
                assertTrue(rows.getBoolean("eligible"))
                assertEquals(validUntil, rows.getTimestamp("valid_until").toInstant().atZone(ZoneOffset.UTC).toLocalDate())
}
}
}
        dataSource.connection.use { connection ->
connection.prepareStatement(
                "select count(*) from finance_audit where action='STUDENT_ELIGIBILITY_SET'").use { statement ->
statement.executeQuery().use { rows ->
assertTrue(rows.next())
                assertEquals(1, rows.getInt(1))
}
}
}
    }

    @Test
    fun successfulMutationsPersistBoundedAuditAndCollectionMetrics() {
        val demand = service.createDemand(operator(), "audit-metric-demand", demand("2026-09-10", BigDecimal.ZERO))
        val payment = service.pay(student(), "audit-metric-payment", PaymentCommand(INSTITUTION,
                demand.demandId, BigDecimal("10.00"), "SUCCESS", "audit-metric-provider", "collect"))

        assertEquals("SUCCEEDED", payment.status)
        assertEquals(1.0, metrics.get("finance.payments").tag("status", "SUCCEEDED").counter().count())
        dataSource.connection.use { connection ->
connection.prepareStatement("select action, outcome, actor_id, reason from finance_audit where demand_id=? order by created_at").use { statement ->
statement.setObject(1, demand.demandId)
            statement.executeQuery().use { rows ->
assertTrue(rows.next())
                assertEquals("DEMAND_CREATED", rows.getString("action"))
                assertEquals("SUCCESS", rows.getString("outcome"))
                assertEquals("operator", rows.getString("actor_id"))
                assertEquals("fee assessment", rows.getString("reason"))
                assertTrue(rows.next())
                assertEquals("PAYMENT_SUCCEEDED", rows.getString("action"))
                assertEquals("SUCCESS", rows.getString("outcome"))
                assertEquals("student", rows.getString("actor_id"))
                assertEquals("collect", rows.getString("reason"))
}
}
}
    }

    @Test
    fun paymentPersistsTraceContextWithoutSensitiveLabels() {
        val demand = service.createDemand(operator(), "trace-payment-demand", demand("2026-09-11", BigDecimal.ZERO))
        val correlation = UUID.randomUUID()
        val traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        service.pay(student(), "trace-payment-key", PaymentCommand(INSTITUTION, demand.demandId,
                BigDecimal("10.00"), "SUCCESS", "trace-provider", "collect"), correlation, traceparent)
        dataSource.connection.use { connection ->
connection.prepareStatement("select correlation_id, traceparent from finance_audit where demand_id=? and action='PAYMENT_SUCCEEDED'").use { statement ->
statement.setObject(1, demand.demandId)
            statement.executeQuery().use { rows ->
assertTrue(rows.next())
                assertEquals(correlation, rows.getObject("correlation_id", UUID::class.java))
                assertEquals(traceparent, rows.getString("traceparent"))
}
}
}
        dataSource.connection.use { connection ->
connection.prepareStatement("select correlation_id, traceparent from finance_outbox where demand_id=? and action='PAYMENT_SUCCEEDED'").use { statement ->
statement.setObject(1, demand.demandId)
            statement.executeQuery().use { rows ->
assertTrue(rows.next())
                assertEquals(correlation, rows.getObject("correlation_id", UUID::class.java))
                assertEquals(traceparent, rows.getString("traceparent"))
}
}
}
    }

    @Test
    fun callbackAndManualReceiptPersistTraceContext() {
        val demand = service.createDemand(operator(), "trace-callback-demand", demand("2026-09-12", BigDecimal.ZERO))
        val callbackCorrelation = UUID.randomUUID()
        val callbackTrace = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        service.callback(callback(), "trace-callback-key", CallbackCommand(INSTITUTION, demand.demandId,
                BigDecimal("10.00"), "trace-callback-provider", "SUCCESS", "callback"),
                callbackCorrelation, callbackTrace)
        val receiptCorrelation = UUID.randomUUID()
        val receiptTrace = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b8-01"
        val receiptDemand = service.createDemand(operator(), "trace-receipt-demand", demand("2026-09-13", BigDecimal.ZERO))
        service.recordManualReceipt(operator(), "trace-receipt-key", ReceiptCommand(INSTITUTION, receiptDemand.demandId,
                BigDecimal("10.00"), "cash desk"), receiptCorrelation, receiptTrace)
        dataSource.connection.use { connection ->
connection.prepareStatement("select action, correlation_id, traceparent from finance_audit where demand_id in (?, ?) order by created_at").use { statement ->
statement.setObject(1, demand.demandId)
            statement.setObject(2, receiptDemand.demandId)
            statement.executeQuery().use { rows ->
while (rows.next()) {
                    if ("PAYMENT_SUCCEEDED".equals(rows.getString("action"))) {
                        assertEquals(callbackCorrelation, rows.getObject("correlation_id", UUID::class.java))
                        assertEquals(callbackTrace, rows.getString("traceparent"))
                    }
                    if ("PAYMENT_RECONCILED".equals(rows.getString("action"))) {
                        assertEquals(receiptCorrelation, rows.getObject("correlation_id", UUID::class.java))
                        assertEquals(receiptTrace, rows.getString("traceparent"))
                    }
                }
}
}
}
    }

    @Test
    fun feeStructureAndInstalmentAreScopedAndIdempotent() {
        val fee = service.createFeeStructure(operator(), "default-fee-key",
                FeeStructureCommand(INSTITUTION, TERM, "Tuition", BigDecimal("100.00"), "fixture setup"))
        val duplicateFee = service.createFeeStructure(operator(), "default-fee-key",
                FeeStructureCommand(INSTITUTION, TERM, "Tuition", BigDecimal("100.00"), "fixture setup"))
        val demand = service.createDemand(operator(), "demand-key-6", demand("2026-09-04", BigDecimal.ZERO))
        val instalment = service.createInstalment(operator(), "instalment-key-1",
                InstalmentCommand(INSTITUTION, demand.demandId, BigDecimal("30.00"), "2026-09-15",
                        "schedule"))
        val duplicateInstalment = service.createInstalment(operator(), "instalment-key-1",
                InstalmentCommand(INSTITUTION, demand.demandId, BigDecimal("30.00"), "2026-09-15",
                        "schedule"))

        assertTrue(fee.duplicate)
        assertTrue(duplicateFee.duplicate)
        assertEquals("DUE", instalment.status)
        assertTrue(duplicateInstalment.duplicate)
        assertThrows(FinanceException::class.java, { service.createFeeStructure(operator(), "default-fee-key",
                FeeStructureCommand(INSTITUTION, TERM, "Tuition", BigDecimal("101.00"), "changed")) })
        assertThrows(FinanceException::class.java, { service.createInstalment(operator(), "instalment-key-1",
                InstalmentCommand(INSTITUTION, demand.demandId, BigDecimal("31.00"), "2026-09-15",
                        "changed")) })
        assertThrows(FinanceException::class.java, { service.createInstalment(operator(), "instalment-key-2",
                InstalmentCommand(INSTITUTION, demand.demandId, BigDecimal("71.00"), "2026-09-16",
                        "over schedule")) })
    }

    @Test
    fun concessionAndBalanceBoundariesFailClosed() {
        assertThrows(FinanceException::class.java, { service.createDemand(operator(), "demand-key-negative",
                DemandCommand(INSTITUTION, STUDENT, TERM, BigDecimal("100.00"), BigDecimal("-1.00"),
                        "2026-09-01", "invalid")) })
        val nullConcession = service.createDemand(operator(), "demand-key-null-concession",
                DemandCommand(INSTITUTION, STUDENT, TERM, BigDecimal("100.00"), null,
                        "2026-09-01", "valid"))
        assertEquals(BigDecimal("100.00"), nullConcession.outstanding)
        val demand = service.createDemand(operator(), "demand-key-boundary",
                demand("2026-09-05", BigDecimal.ZERO))
        assertThrows(FinanceException::class.java, { service.pay(student(), "payment-key-too-large",
                PaymentCommand(INSTITUTION, demand.demandId, BigDecimal("101.00"), "SUCCESS",
                        "provider-too-large", "invalid")) })
        val paid = service.pay(student(), "payment-key-exact",
                PaymentCommand(INSTITUTION, demand.demandId, BigDecimal("100.00"), "SUCCESS",
                        "provider-exact", "collect"))
        assertEquals("SUCCEEDED", paid.status)
    }

    @Test
    fun missingDemandAndProviderDemandMismatchAreRejected() {
        val missingDemand = UUID.randomUUID()
        assertThrows(FinanceException::class.java, { service.pay(student(), "payment-key-missing",
                PaymentCommand(INSTITUTION, missingDemand, BigDecimal("10.00"), "SUCCESS",
                        "provider-missing", "invalid")) })
        val missingInstalment = assertThrows(FinanceException::class.java, { service.createInstalment(operator(),
                "instalment-key-missing", InstalmentCommand(INSTITUTION, missingDemand, BigDecimal("10.00"),
                        "2026-09-01", "schedule")) })
        assertEquals(FinanceError.INVALID_REQUEST, missingInstalment.error())
        val first = service.createDemand(operator(), "demand-key-provider-a",
                demand("2026-09-06", BigDecimal.ZERO))
        val second = service.createDemand(operator(), "demand-key-provider-b",
                demand("2026-09-07", BigDecimal.ZERO))
        service.pay(student(), "payment-key-provider-a", PaymentCommand(INSTITUTION, first.demandId,
                BigDecimal("10.00"), "SUCCESS", "provider-shared", "collect"))
        assertThrows(FinanceException::class.java, { service.callback(callback(), "callback-key-provider-b",
                CallbackCommand(INSTITUTION, second.demandId, BigDecimal("10.00"), "provider-shared",
                        "SUCCESS", "conflict")) })
    }

    @Test
    fun pendingReconciliationCannotOverdrawBalance() {
        dataSource.connection.use { c ->
c.createStatement().use { s ->
s.executeUpdate("update fee_structures set amount=10")
}
}
        val demand = service.createDemand(operator(), "demand-key-pending-boundary",
                DemandCommand(INSTITUTION, STUDENT, TERM, BigDecimal("10.00"), BigDecimal.ZERO,
                        "2026-09-08", "fee"))
        service.pay(student(), "payment-key-pending-boundary", PaymentCommand(INSTITUTION, demand.demandId,
                BigDecimal("10.00"), "PENDING", "provider-pending-boundary", "awaiting"))
        service.pay(student(), "payment-key-collected-boundary", PaymentCommand(INSTITUTION, demand.demandId,
                BigDecimal("10.00"), "SUCCESS", "provider-collected-boundary", "collect"))
        assertThrows(FinanceException::class.java, { service.callback(callback(), "callback-key-pending-boundary",
                CallbackCommand(INSTITUTION, demand.demandId, BigDecimal("10.00"),
                        "provider-pending-boundary", "RECONCILED", "overdraw")) })
    }

    @Test
    fun successFailureAndProviderRetriesAreSafe() {
        val demand = service.createDemand(operator(), "demand-key-3", demand("2026-09-02", BigDecimal.ZERO))
        val success = PaymentCommand(INSTITUTION, demand.demandId, BigDecimal("25.00"),
                "SUCCESS", "provider-1", "student payment")
        val first = service.pay(student(), "payment-key-1", success)
        val retryByKey = service.pay(student(), "payment-key-1", success)
        val retryByProvider = service.callback(callback(), "callback-key-1", CallbackCommand(INSTITUTION,
                demand.demandId, BigDecimal("25.00"), "provider-1", "SUCCESS", "provider callback"))
        val reconciledSuccess = service.callback(callback(), "callback-key-reconcile-success",
                CallbackCommand(INSTITUTION, demand.demandId, BigDecimal("25.00"), "provider-1",
                        "RECONCILED", "ledger confirmed"))
        val reconciledRetry = service.callback(callback(), "callback-key-reconcile-success",
                CallbackCommand(INSTITUTION, demand.demandId, BigDecimal("25.00"), "provider-1",
                        "RECONCILED", "ledger confirmed"))

        assertEquals("SUCCEEDED", first.status)
        assertTrue(retryByKey.duplicate)
        assertTrue(retryByProvider.duplicate)
        assertEquals("RECONCILED", reconciledSuccess.status)
        assertTrue(reconciledRetry.duplicate)

        val pending = service.pay(student(), "payment-key-pending", PaymentCommand(INSTITUTION,
                demand.demandId, BigDecimal("15.00"), "PENDING", "provider-pending", "awaiting bank"))
        val reconciled = service.callback(callback(), "callback-key-reconcile", CallbackCommand(INSTITUTION,
                demand.demandId, BigDecimal("15.00"), "provider-pending", "RECONCILED", "bank confirmed"))
        assertEquals("PENDING", pending.status)
        assertEquals("RECONCILED", reconciled.status)

        val failed = service.pay(student(), "payment-key-2", PaymentCommand(INSTITUTION,
                demand.demandId, BigDecimal("10.00"), "FAIL", "provider-2", "declined"))
        assertEquals("FAILED", failed.status)
        assertThrows(FinanceException::class.java, { service.callback(callback(), "callback-key-2",
                CallbackCommand(INSTITUTION, demand.demandId, BigDecimal("26.00"), "provider-1",
                        "SUCCESS", "provider conflict")) })

        dataSource.connection.use { connection ->
connection.createStatement().use { statement ->
statement.executeQuery("select outstanding,status from demands where demand_id='" +
               demand.demandId + "'").use { rows ->
assertTrue(rows.next())
            assertEquals(BigDecimal("60.00"), rows.getBigDecimal(1))
            assertEquals("OUTSTANDING", rows.getString(2))
}
}
}
    }

    @Test
    fun manualReceiptReconcilesOnceWithoutProviderCall() {
        val demand = service.createDemand(operator(), "manual-receipt-demand", demand("2026-09-10", BigDecimal.ZERO))
        val receipt = service.recordManualReceipt(operator(), "manual-receipt-key",
                ReceiptCommand(INSTITUTION, demand.demandId, BigDecimal("100.00"), "cash desk"))
        val duplicate = service.recordManualReceipt(operator(), "manual-receipt-key",
                ReceiptCommand(INSTITUTION, demand.demandId, BigDecimal("100.00"), "cash desk"))

        assertEquals("RECONCILED", receipt.status)
        assertTrue(duplicate.duplicate)
        dataSource.connection.use { connection ->
connection.createStatement().use { statement ->
statement.executeQuery("select outstanding,status from demands where demand_id='" +
               demand.demandId + "'").use { rows ->
assertTrue(rows.next())
            assertEquals(BigDecimal("0.00"), rows.getBigDecimal(1))
            assertEquals("PAID", rows.getString(2))
}
}
}
        dataSource.connection.use { connection ->
connection.createStatement().use { statement ->
statement.executeQuery("select count(*) from receipts where demand_id='" +
               demand.demandId + "'").use { rows ->
assertTrue(rows.next())
            assertEquals(1, rows.getInt(1))
}
}
}
    }

    @Test
    fun assessmentRejectsMissingExpiredAndAmbiguousEligibility() {
        dataSource.connection.use { c ->
c.createStatement().use { s ->
s.executeUpdate("update finance_student_eligibility set valid_until=now()-interval '1 second'")
}
}
        assertThrows(FinanceException::class.java, { service.createDemand(operator(), "expired-student", demand("2026-09-01", BigDecimal.ZERO)) })
        dataSource.connection.use { c ->
c.createStatement().use { s ->
s.executeUpdate("update finance_student_eligibility set valid_until=now()+interval '1 day'")
}
}
        service.createFeeStructure(operator(), "ambiguous-structure", FeeStructureCommand(INSTITUTION, TERM,
                "Second", BigDecimal("100.00"), "setup"))
        assertThrows(FinanceException::class.java, { service.createDemand(operator(), "ambiguous-demand", demand("2026-09-01", BigDecimal.ZERO)) })
    }

    @Test
    fun callbackKeysBindIntentAndLateSuccessPreservesReconciliation() {
        val demand = service.createDemand(operator(), "callback-integrity-demand", demand("2026-09-01", BigDecimal.ZERO))
        service.pay(student(), "callback-integrity-payment", PaymentCommand(INSTITUTION, demand.demandId,
                BigDecimal("10.00"), "PENDING", "callback-integrity-provider", "pending"))
        service.pay(student(), "alternate-command-key", PaymentCommand(INSTITUTION, demand.demandId,
                BigDecimal("10.00"), "PENDING", "callback-integrity-provider", "retry"))
        assertThrows(FinanceException::class.java, { service.pay(student(), "alternate-command-key",
                PaymentCommand(INSTITUTION, demand.demandId, BigDecimal.ONE, "PENDING", "different-provider", "changed")) })
        val collected = CallbackCommand(INSTITUTION, demand.demandId, BigDecimal("10.0"),
                "callback-integrity-provider", "SUCCESS", "collected")
        assertEquals("SUCCEEDED", service.callback(callback(), "callback-integrity-key", collected).status)
        assertTrue(service.callback(callback(), "callback-integrity-key", collected).duplicate)
        assertThrows(FinanceException::class.java, { service.callback(callback(), "callback-integrity-key",
                CallbackCommand(INSTITUTION, demand.demandId, BigDecimal("11.00"), "other-provider", "SUCCESS", "conflict")) })
        service.callback(callback(), "callback-integrity-reconcile", CallbackCommand(INSTITUTION, demand.demandId,
                BigDecimal("10.00"), "callback-integrity-provider", "RECONCILED", "reconcile"))
        assertEquals("RECONCILED", service.callback(callback(), "callback-integrity-late", collected).status)
        val other = Authentication.build("other", listOf("student"), mapOf("iss" to "https://issuer.test", "sub" to "other", "aud" to "finance", "institution_id" to INSTITUTION.toString(), "student_id" to UUID.randomUUID().toString()))
        assertThrows(FinanceException::class.java, { service.pay(other, "other-student-key", PaymentCommand(INSTITUTION,
                demand.demandId, BigDecimal.ONE, "SUCCESS", "other-student-provider", "pay")) })
        dataSource.connection.use { c ->
c.createStatement().use { s ->
s.executeQuery("select count(*) from receipts").use { r ->
assertTrue(r.next())
assertEquals(1, r.getInt(1))
}
}
}
    }

    @Test
    fun outboxRetriesRecoverAndEventuallyQuarantine() {
        assertEquals(0, service.deliverOutbox { _, _, _, _, _, _, _ -> throw IllegalStateException("synthetic outage") })
        assertEquals(1.0, metrics.get("finance.outbox.retry").counter().count())
        assertEquals(1, auditCount("RETRY"))
        makeOutboxAvailable()
        FinanceAccountingDelivery(service).deliver()
        assertEquals(1.0, metrics.get("finance.outbox.delivered").counter().count())
        assertEquals(1, accountingProjectionCount())
        assertEquals(0, service.deliverOutbox { _, _, _, _, _, _, _ -> throw AssertionError("must not redeliver") })
        assertEquals(1, accountingProjectionCount())
        service.createDemand(operator(), "outbox-demand", demand("2026-09-01", BigDecimal.ZERO))
        repeat(3) {
            makeOutboxAvailable()
            service.deliverOutbox { _, _, _, _, _, _, _ -> throw IllegalStateException("synthetic outage") }
        }
        assertEquals(1.0, metrics.get("finance.outbox.dlq").counter().count())
        assertEquals(1, auditCount("DLQ"))
        dataSource.connection.use { c ->
c.createStatement().use { s ->
s.executeQuery("select count(*) from finance_outbox where status='DLQ'").use { r ->
assertTrue(r.next())
assertEquals(1, r.getInt(1))
}
}
}
        val poisoned: UUID
        dataSource.connection.use { c ->
c.createStatement().use { s ->
s.executeQuery("select event_id from finance_outbox where status='DLQ'").use { r ->
assertTrue(r.next())
poisoned = r.getObject(1, UUID::class.java)
}
}
}
        assertThrows(FinanceException::class.java, { service.replayOutbox(student(), INSTITUTION, poisoned, "retry") })
        assertThrows(FinanceException::class.java, { service.replayOutbox(operator(), UUID.randomUUID(), poisoned, "retry") })
        assertEquals(HttpStatus.OK, FinanceController(service).replay(operator(), poisoned,
                FinanceController.ReplayCommand(INSTITUTION, "dependency recovered")).status)
        FinanceAccountingDelivery(service).deliver()
        assertThrows(FinanceException::class.java, { service.replayOutbox(operator(), INSTITUTION, poisoned, "already delivered") })
        assertThrows(FinanceException::class.java, { service.deliverOutbox(null) })
    }

    @Test
    fun accountingProjectionPreservesTraceContext() {
        val demand = service.createDemand(operator(), "accounting-trace-demand",
                demand("2026-09-20", BigDecimal.ZERO))
        val correlation = UUID.randomUUID()
        val traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        service.pay(student(), "accounting-trace-payment", PaymentCommand(INSTITUTION, demand.demandId,
                BigDecimal("10.00"), "SUCCESS", "accounting-trace-provider", "collect"), correlation, traceparent)

        FinanceAccountingDelivery(service).deliver()
        dataSource.connection.use { connection ->
connection.prepareStatement(
                     "select correlation_id, traceparent from finance_accounting_projection where demand_id=? and action='PAYMENT_SUCCEEDED'").use { statement ->
statement.setObject(1, demand.demandId)
            statement.executeQuery().use { rows ->
assertTrue(rows.next())
                assertEquals(correlation, rows.getObject("correlation_id", UUID::class.java))
                assertEquals(traceparent, rows.getString("traceparent"))
}
}
}
    }

    private fun accountingProjectionCount(): Int {
        dataSource.connection.use { connection ->
connection.createStatement().use { statement ->
statement.executeQuery("select count(*) from finance_accounting_projection").use { rows ->
assertTrue(rows.next())
            return rows.getInt(1)
}
}
}
    }

    private fun auditCount(outcome: String): Int {
        dataSource.connection.use { connection ->
connection.prepareStatement("select count(*) from finance_audit where action like 'ACCOUNTING_DELIVERY_%' and outcome=?").use { statement ->
statement.setString(1, outcome)
            statement.executeQuery().use { rows ->
assertTrue(rows.next())
                return rows.getInt(1)
}
}
}
    }

    private fun makeOutboxAvailable() {
        dataSource.connection.use { c ->
c.createStatement().use { s ->
s.executeUpdate("update finance_outbox set available_at=now()-interval '1 second'")
}
}
    }

    @Test
    fun fractionalCentsAndOversizedMoneyFailBeforeStorage() {
        for (amount in listOf("0.001", "10000000000000000")) {
            assertThrows(FinanceException::class.java, { service.pay(student(), "invalid-money-key",
                    PaymentCommand(INSTITUTION, DEMAND, BigDecimal(amount), "SUCCESS", "invalid-money", "pay")) })
        }
    }

    @Test
    fun malformedDatesAndMissingTenantAreRejected() {
        assertThrows(FinanceException::class.java, { service.createDemand(operator(), "demand-key-4",
                demand("not-a-date", BigDecimal.ZERO)) })
        assertThrows(FinanceException::class.java, { service.createDemand(null, "demand-key-5",
                demand("2026-09-03", BigDecimal.ZERO)) })
        assertThrows(FinanceException::class.java, { service.createDemand(operator(), "short", demand("2026-09-03", BigDecimal.ZERO)) })
        assertThrows(FinanceException::class.java, { service.createFeeStructure(operator(), "fee-key-2", null) })
        assertThrows(FinanceException::class.java, { service.createFeeStructure(operator(), "fee-key-3",
                FeeStructureCommand(INSTITUTION, TERM, "", BigDecimal("10.00"), "setup")) })
        assertThrows(FinanceException::class.java, { service.createInstalment(operator(), "instalment-key-2", null) })
        assertThrows(FinanceException::class.java, { service.createInstalment(operator(), "instalment-key-3",
                InstalmentCommand(INSTITUTION, DEMAND, BigDecimal("10.00"), "bad-date", "schedule")) })
        assertThrows(FinanceException::class.java, { service.pay(student(), "payment-key-bad", PaymentCommand(
                INSTITUTION, DEMAND, BigDecimal("10.00"), "UNKNOWN", "provider-bad", "bad")) })
        assertThrows(FinanceException::class.java, { service.callback(callback(), "callback-key-bad", CallbackCommand(
                INSTITUTION, DEMAND, BigDecimal("10.00"), "provider-bad", "UNKNOWN", "bad")) })
    }

    @Test
    fun providerRetriesCannotChangePaymentIntentOrReverseCollectedMoney() {
        val demand = service.createDemand(operator(), "retry-boundary-demand", demand("2026-09-01", BigDecimal.ZERO))
        val pending = PaymentCommand(INSTITUTION, demand.demandId, BigDecimal("100.00"),
                "PENDING", "retry-boundary-provider", "pending")
        service.pay(student(), "retry-boundary-payment", pending)
        assertTrue(service.pay(student(), "retry-boundary-provider-retry", pending).duplicate)
        assertThrows(FinanceException::class.java, { service.pay(student(), "retry-boundary-payment",
                PaymentCommand(INSTITUTION, demand.demandId, BigDecimal.ONE, "PENDING", "other", "changed")) })
        assertEquals("SUCCEEDED", service.callback(callback(), "retry-boundary-success",
                CallbackCommand(INSTITUTION, demand.demandId, BigDecimal("100.00"),
                        "retry-boundary-provider", "SUCCESS", "collected")).status)
        assertThrows(FinanceException::class.java, { service.callback(callback(), "retry-boundary-reversal",
                CallbackCommand(INSTITUTION, demand.demandId, BigDecimal("100.00"),
                        "retry-boundary-provider", "FAIL", "invalid reversal")) })
    }

    @Test
    fun failedPendingPaymentDoesNotCollectMoneyAndNewCallbackCanCollect() {
        val demand = service.createDemand(operator(), "pending-failure-demand", demand("2026-09-01", BigDecimal.ZERO))
        service.pay(student(), "pending-failure-payment", PaymentCommand(INSTITUTION, demand.demandId,
                BigDecimal.TEN, "PENDING", "pending-failure-provider", "pending"))
        assertEquals("FAILED", service.callback(callback(), "pending-failure-callback",
                CallbackCommand(INSTITUTION, demand.demandId, BigDecimal.TEN,
                        "pending-failure-provider", "FAIL", "declined")).status)
        assertEquals("SUCCEEDED", service.callback(callback(), "fresh-provider-callback",
                CallbackCommand(INSTITUTION, demand.demandId, BigDecimal("100.00"),
                        "fresh-provider-reference", "SUCCESS", "collected")).status)
        assertEquals(1.0, metrics.get("finance.payments").tag("status", "FAILED").counter().count())
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "select action from finance_audit where demand_id=? order by created_at, action",
            ).use { statement ->
                statement.setObject(1, demand.demandId)
                statement.executeQuery().use { rows ->
                    val actions = mutableListOf<String>()
                    while (rows.next()) actions.add(rows.getString(1))
                    assertTrue(actions.contains("PAYMENT_FAILED"), "Expected PAYMENT_FAILED in audit: $actions")
                    assertTrue(actions.contains("PAYMENT_SUCCEEDED"), "Expected PAYMENT_SUCCEEDED in audit: $actions")
                    assertFalse(actions.contains("PAYMENT_RECONCILED"), "Unexpected PAYMENT_RECONCILED in audit: $actions")
                }
            }
            connection.prepareStatement(
                "select action from finance_outbox where demand_id=? order by created_at, action",
            ).use { statement ->
                statement.setObject(1, demand.demandId)
                statement.executeQuery().use { rows ->
                    val actions = mutableListOf<String>()
                    while (rows.next()) actions.add(rows.getString(1))
                    assertTrue(actions.contains("PAYMENT_FAILED"), "Expected PAYMENT_FAILED in outbox: $actions")
                    assertTrue(actions.contains("PAYMENT_SUCCEEDED"), "Expected PAYMENT_SUCCEEDED in outbox: $actions")
                    assertFalse(actions.contains("PAYMENT_RECONCILED"), "Unexpected PAYMENT_RECONCILED in outbox: $actions")
                }
            }
        }
    }

    @Test
    fun idempotencyNormalizesBigDecimalScale() {
        val first = service.createFeeStructure(
            operator(),
            "scale-norm-fee-key",
            FeeStructureCommand(INSTITUTION, TERM, "Lab Fee", BigDecimal("10.0"), "setup"),
        )
        val second = service.createFeeStructure(
            operator(),
            "scale-norm-fee-key",
            FeeStructureCommand(INSTITUTION, TERM, "Lab Fee", BigDecimal("10.00"), "setup"),
        )
        assertFalse(first.duplicate)
        assertTrue(second.duplicate)
        assertEquals(first.feeStructureId, second.feeStructureId)
    }

    @Test
    fun uniqueConstraintConflictRecoversExistingRecordIdempotently() {
        val raceFeeTerm = UUID.fromString("00000000-0000-0000-0000-000000000302")
        val feeCmd = FeeStructureCommand(INSTITUTION, raceFeeTerm, "Race Fee", BigDecimal("100.00"), "setup")
        val createdFee = service.createFeeStructure(operator(), "race-fee-key", feeCmd)
        val demandCmd = demand("2026-09-15", BigDecimal("0.00"))
        val createdDemand = service.createDemand(operator(), "race-demand-key", demandCmd)
        val instalmentCmd = InstalmentCommand(INSTITUTION, createdDemand.demandId, BigDecimal("25.00"), "2026-09-01", "schedule")
        val createdInstalment = service.createInstalment(operator(), "race-instalment-key", instalmentCmd)
        val validUntil = LocalDate.now(ZoneOffset.UTC).plusDays(30).toString()
        val eligibilityCmd = EligibilityCommand(INSTITUTION, TERM, STUDENT, true, validUntil, "eligible")
        service.setEligibility(operator(), "race-eligibility-key", eligibilityCmd)
        val paymentCmd = PaymentCommand(INSTITUTION, createdDemand.demandId, BigDecimal("10.00"), "SUCCESS", "race-provider", "pay")
        val createdPayment = service.pay(student(), "race-payment-key", paymentCmd)

        val racingService = FinanceService(hideFirstKeyLookupDataSource(), FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed"), metrics)
        assertEquals(createdFee.copy(duplicate = true), racingService.createFeeStructure(operator(), "race-fee-key", feeCmd))
        assertEquals(createdDemand.copy(outstanding = BigDecimal("90.00"), duplicate = true), racingService.createDemand(operator(), "race-demand-key", demandCmd))
        assertEquals(createdInstalment.copy(duplicate = true), racingService.createInstalment(operator(), "race-instalment-key", instalmentCmd))
        assertEquals(mapOf("status" to "DUPLICATE", "studentId" to STUDENT), racingService.setEligibility(operator(), "race-eligibility-key", eligibilityCmd))
        assertEquals(createdPayment.copy(duplicate = true), racingService.pay(student(), "race-payment-key", paymentCmd))
    }

    private fun hideFirstKeyLookupDataSource(): DataSource {
        var skipNextLookup = false
        return Proxy.newProxyInstance(DataSource::class.java.classLoader, arrayOf(DataSource::class.java)) { _, method, args ->
            val result = if (args == null) method.invoke(dataSource) else method.invoke(dataSource, *args)
            if ("getConnection" != method.name || result !is Connection) {
                return@newProxyInstance result
            }
            skipNextLookup = true
            Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, connMethod, connArgs ->
                val connResult = if (connArgs == null) connMethod.invoke(result) else connMethod.invoke(result, *connArgs)
                if ("prepareStatement" != connMethod.name || connResult !is PreparedStatement) {
                    return@newProxyInstance connResult
                }
                val sql = connArgs?.getOrNull(0) as? String ?: ""
                if (!skipNextLookup || !sql.contains("idempotency_key=?")) {
                    return@newProxyInstance connResult
                }
                Proxy.newProxyInstance(PreparedStatement::class.java.classLoader, arrayOf(PreparedStatement::class.java)) { _, stmtMethod, stmtArgs ->
                    val stmtResult = if (stmtArgs == null) stmtMethod.invoke(connResult) else stmtMethod.invoke(connResult, *stmtArgs)
                    if ("executeQuery" != stmtMethod.name || stmtResult !is ResultSet || !skipNextLookup) {
                        return@newProxyInstance stmtResult
                    }
                    skipNextLookup = false
                    Proxy.newProxyInstance(ResultSet::class.java.classLoader, arrayOf(ResultSet::class.java)) { _, rsMethod, rsArgs ->
                        if ("next" == rsMethod.name) false
                        else if (rsArgs == null) rsMethod.invoke(stmtResult) else rsMethod.invoke(stmtResult, *rsArgs)
                    } as ResultSet
                } as PreparedStatement
            } as Connection
        } as DataSource
    }

    private fun demand(dueDate: String, concession: BigDecimal): DemandCommand {
        return DemandCommand(INSTITUTION, STUDENT, TERM, BigDecimal("100.00"), concession, dueDate,
                "fee assessment")
    }

    private fun operator(): Authentication {
        return Authentication.build("operator", listOf("finance.operator"), mapOf("iss" to "https://issuer.test", "sub" to "operator", "aud" to "finance", "institution_id" to INSTITUTION.toString(), "mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "authenticator-backed"))
    }

    private fun callback(): Authentication {
        return Authentication.build("adapter", listOf("finance.callback"), mapOf("iss" to "https://issuer.test", "sub" to "adapter", "aud" to "finance", "institution_id" to INSTITUTION.toString(), "payment_adapter" to "local"))
    }

    private fun student(): Authentication {
        return Authentication.build("student", listOf("student"), mapOf("iss" to "https://issuer.test", "sub" to "student", "aud" to "finance", "institution_id" to INSTITUTION.toString(), "student_id" to STUDENT.toString()))
    }
}
