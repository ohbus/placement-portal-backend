package com.subhrodip.placementportal.finance;

import io.micronaut.security.authentication.Authentication;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FinanceServiceIntegrationTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID STUDENT = UUID.fromString("00000000-0000-0000-0000-000000000201");
    private static final UUID TERM = UUID.fromString("00000000-0000-0000-0000-000000000301");
    private static final UUID DEMAND = UUID.fromString("00000000-0000-0000-0000-000000000401");
    private PostgreSQLContainer<?> postgres;
    private DataSource dataSource;
    private FinanceService service;
    private SimpleMeterRegistry metrics;

    @BeforeEach
    void startDatabase() throws SQLException {
        postgres = new PostgreSQLContainer<>("postgres:16-alpine");
        postgres.start();
        Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .locations("classpath:db/migration").load().migrate();
        PGSimpleDataSource pg = new PGSimpleDataSource();
        pg.setURL(postgres.getJdbcUrl());
        pg.setUser(postgres.getUsername());
        pg.setPassword(postgres.getPassword());
        dataSource = pg;
        metrics = new SimpleMeterRegistry();
        service = new FinanceService(dataSource, new FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed"), metrics);
        try (Connection c = dataSource.getConnection(); var s = c.createStatement()) {
            s.executeUpdate("insert into finance_student_eligibility values ('" + INSTITUTION + "','" + TERM + "','" + STUDENT + "',true,now()+interval '1 day')");
        }
        service.createFeeStructure(operator(), "default-fee-key", new FeeStructureCommand(INSTITUTION, TERM,
                "Tuition", new BigDecimal("100.00"), "fixture setup"));
    }

    @AfterEach
    void stopDatabase() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Test
    void demandIsScopedAndIdempotent() throws SQLException {
        DemandCommand command = demand("2026-09-01", new BigDecimal("10.00"));
        DemandView first = service.createDemand(operator(), "demand-key-1", command);
        DemandView duplicate = service.createDemand(operator(), "demand-key-1", command);

        assertFalse(first.duplicate());
        assertTrue(duplicate.duplicate());
        assertEquals(new BigDecimal("90.00"), duplicate.outstanding());
        assertThrows(FinanceException.class, () -> service.createDemand(operator(), "demand-key-1",
                new DemandCommand(INSTITUTION, STUDENT, TERM, new BigDecimal("99.00"), BigDecimal.ZERO,
                        "2026-09-01", "changed")));
        assertThrows(FinanceException.class, () -> service.createDemand(operator(), "demand-key-2",
                new DemandCommand(INSTITUTION, STUDENT, TERM, new BigDecimal("10.00"), new BigDecimal("11.00"),
                        "2026-09-01", "invalid")));

        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement();
             var rows = statement.executeQuery("select count(*) from finance_audit")) {
            assertTrue(rows.next());
            assertEquals(2, rows.getInt(1));
        }
    }

    @Test
    void eligibilityProjectionIsInstitutionScopedAndIdempotent() throws SQLException {
        LocalDate validUntil = LocalDate.now(ZoneOffset.UTC).plusDays(180);
        EligibilityCommand command = new EligibilityCommand(INSTITUTION, TERM, STUDENT, true, validUntil.toString(), "academic approval");
        assertEquals("APPLIED", service.setEligibility(operator(), "eligibility-key-1", command).get("status"));
        assertEquals("DUPLICATE", service.setEligibility(operator(), "eligibility-key-1", command).get("status"));
        assertThrows(FinanceException.class, () -> service.setEligibility(operator(), "eligibility-key-1",
                new EligibilityCommand(INSTITUTION, TERM, STUDENT, false, "2030-01-01", "changed")));
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("select eligible, valid_until from finance_student_eligibility where institution_id=? and academic_term_id=? and student_id=?")) {
            statement.setObject(1, INSTITUTION);
            statement.setObject(2, TERM);
            statement.setObject(3, STUDENT);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertTrue(rows.getBoolean("eligible"));
                assertEquals(validUntil, rows.getDate("valid_until").toLocalDate());
            }
        }
        try (Connection connection = dataSource.getConnection(); var statement = connection.prepareStatement(
                "select count(*) from finance_audit where action='STUDENT_ELIGIBILITY_SET'")) {
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
        }
    }

    @Test
    void successfulMutationsPersistBoundedAuditAndCollectionMetrics() throws SQLException {
        DemandView demand = service.createDemand(operator(), "audit-metric-demand", demand("2026-09-10", BigDecimal.ZERO));
        PaymentView payment = service.pay(student(), "audit-metric-payment", new PaymentCommand(INSTITUTION,
                demand.demandId(), new BigDecimal("10.00"), "SUCCESS", "audit-metric-provider", "collect"));

        assertEquals("SUCCEEDED", payment.status());
        assertEquals(1.0, metrics.get("finance.payments").tag("status", "SUCCEEDED").counter().count());
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("select action, outcome, actor_id, reason from finance_audit where demand_id=? order by created_at")) {
            statement.setObject(1, demand.demandId());
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("DEMAND_CREATED", rows.getString("action"));
                assertEquals("SUCCESS", rows.getString("outcome"));
                assertEquals("operator", rows.getString("actor_id"));
                assertEquals("fee assessment", rows.getString("reason"));
                assertTrue(rows.next());
                assertEquals("PAYMENT_SUCCEEDED", rows.getString("action"));
                assertEquals("SUCCESS", rows.getString("outcome"));
                assertEquals("student", rows.getString("actor_id"));
                assertEquals("collect", rows.getString("reason"));
            }
        }
    }

    @Test
    void paymentPersistsTraceContextWithoutSensitiveLabels() throws SQLException {
        DemandView demand = service.createDemand(operator(), "trace-payment-demand", demand("2026-09-11", BigDecimal.ZERO));
        UUID correlation = UUID.randomUUID();
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        service.pay(student(), "trace-payment-key", new PaymentCommand(INSTITUTION, demand.demandId(),
                new BigDecimal("10.00"), "SUCCESS", "trace-provider", "collect"), correlation, traceparent);
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("select correlation_id, traceparent from finance_audit where demand_id=? and action='PAYMENT_SUCCEEDED'")) {
            statement.setObject(1, demand.demandId());
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(correlation, rows.getObject("correlation_id", UUID.class));
                assertEquals(traceparent, rows.getString("traceparent"));
            }
        }
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("select correlation_id, traceparent from finance_outbox where demand_id=? and action='PAYMENT_SUCCEEDED'")) {
            statement.setObject(1, demand.demandId());
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(correlation, rows.getObject("correlation_id", UUID.class));
                assertEquals(traceparent, rows.getString("traceparent"));
            }
        }
    }

    @Test
    void callbackAndManualReceiptPersistTraceContext() throws SQLException {
        DemandView demand = service.createDemand(operator(), "trace-callback-demand", demand("2026-09-12", BigDecimal.ZERO));
        UUID callbackCorrelation = UUID.randomUUID();
        String callbackTrace = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        service.callback(callback(), "trace-callback-key", new CallbackCommand(INSTITUTION, demand.demandId(),
                new BigDecimal("10.00"), "trace-callback-provider", "SUCCESS", "callback"),
                callbackCorrelation, callbackTrace);
        UUID receiptCorrelation = UUID.randomUUID();
        String receiptTrace = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b8-01";
        DemandView receiptDemand = service.createDemand(operator(), "trace-receipt-demand", demand("2026-09-13", BigDecimal.ZERO));
        service.recordManualReceipt(operator(), "trace-receipt-key", new ReceiptCommand(INSTITUTION, receiptDemand.demandId(),
                new BigDecimal("10.00"), "cash desk"), receiptCorrelation, receiptTrace);
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("select action, correlation_id, traceparent from finance_audit where demand_id in (?, ?) order by created_at")) {
            statement.setObject(1, demand.demandId());
            statement.setObject(2, receiptDemand.demandId());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) {
                    if ("PAYMENT_SUCCEEDED".equals(rows.getString("action"))) {
                        assertEquals(callbackCorrelation, rows.getObject("correlation_id", UUID.class));
                        assertEquals(callbackTrace, rows.getString("traceparent"));
                    }
                    if ("PAYMENT_RECONCILED".equals(rows.getString("action"))) {
                        assertEquals(receiptCorrelation, rows.getObject("correlation_id", UUID.class));
                        assertEquals(receiptTrace, rows.getString("traceparent"));
                    }
                }
            }
        }
    }

    @Test
    void feeStructureAndInstalmentAreScopedAndIdempotent() {
        FeeStructureView fee = service.createFeeStructure(operator(), "default-fee-key",
                new FeeStructureCommand(INSTITUTION, TERM, "Tuition", new BigDecimal("100.00"), "fixture setup"));
        FeeStructureView duplicateFee = service.createFeeStructure(operator(), "default-fee-key",
                new FeeStructureCommand(INSTITUTION, TERM, "Tuition", new BigDecimal("100.00"), "fixture setup"));
        DemandView demand = service.createDemand(operator(), "demand-key-6", demand("2026-09-04", BigDecimal.ZERO));
        InstalmentView instalment = service.createInstalment(operator(), "instalment-key-1",
                new InstalmentCommand(INSTITUTION, demand.demandId(), new BigDecimal("30.00"), "2026-09-15",
                        "schedule"));
        InstalmentView duplicateInstalment = service.createInstalment(operator(), "instalment-key-1",
                new InstalmentCommand(INSTITUTION, demand.demandId(), new BigDecimal("30.00"), "2026-09-15",
                        "schedule"));

        assertTrue(fee.duplicate());
        assertTrue(duplicateFee.duplicate());
        assertEquals("DUE", instalment.status());
        assertTrue(duplicateInstalment.duplicate());
        assertThrows(FinanceException.class, () -> service.createFeeStructure(operator(), "default-fee-key",
                new FeeStructureCommand(INSTITUTION, TERM, "Tuition", new BigDecimal("101.00"), "changed")));
        assertThrows(FinanceException.class, () -> service.createInstalment(operator(), "instalment-key-1",
                new InstalmentCommand(INSTITUTION, demand.demandId(), new BigDecimal("31.00"), "2026-09-15",
                        "changed")));
        assertThrows(FinanceException.class, () -> service.createInstalment(operator(), "instalment-key-2",
                new InstalmentCommand(INSTITUTION, demand.demandId(), new BigDecimal("71.00"), "2026-09-16",
                        "over schedule")));
    }

    @Test
    void concessionAndBalanceBoundariesFailClosed() {
        assertThrows(FinanceException.class, () -> service.createDemand(operator(), "demand-key-negative",
                new DemandCommand(INSTITUTION, STUDENT, TERM, new BigDecimal("100.00"), new BigDecimal("-1.00"),
                        "2026-09-01", "invalid")));
        DemandView nullConcession = service.createDemand(operator(), "demand-key-null-concession",
                new DemandCommand(INSTITUTION, STUDENT, TERM, new BigDecimal("100.00"), null,
                        "2026-09-01", "valid"));
        assertEquals(new BigDecimal("100.00"), nullConcession.outstanding());
        DemandView demand = service.createDemand(operator(), "demand-key-boundary",
                demand("2026-09-05", BigDecimal.ZERO));
        assertThrows(FinanceException.class, () -> service.pay(student(), "payment-key-too-large",
                new PaymentCommand(INSTITUTION, demand.demandId(), new BigDecimal("101.00"), "SUCCESS",
                        "provider-too-large", "invalid")));
        PaymentView paid = service.pay(student(), "payment-key-exact",
                new PaymentCommand(INSTITUTION, demand.demandId(), new BigDecimal("100.00"), "SUCCESS",
                        "provider-exact", "collect"));
        assertEquals("SUCCEEDED", paid.status());
    }

    @Test
    void missingDemandAndProviderDemandMismatchAreRejected() {
        UUID missingDemand = UUID.randomUUID();
        assertThrows(FinanceException.class, () -> service.pay(student(), "payment-key-missing",
                new PaymentCommand(INSTITUTION, missingDemand, new BigDecimal("10.00"), "SUCCESS",
                        "provider-missing", "invalid")));
        DemandView first = service.createDemand(operator(), "demand-key-provider-a",
                demand("2026-09-06", BigDecimal.ZERO));
        DemandView second = service.createDemand(operator(), "demand-key-provider-b",
                demand("2026-09-07", BigDecimal.ZERO));
        service.pay(student(), "payment-key-provider-a", new PaymentCommand(INSTITUTION, first.demandId(),
                new BigDecimal("10.00"), "SUCCESS", "provider-shared", "collect"));
        assertThrows(FinanceException.class, () -> service.callback(callback(), "callback-key-provider-b",
                new CallbackCommand(INSTITUTION, second.demandId(), new BigDecimal("10.00"), "provider-shared",
                        "SUCCESS", "conflict")));
    }

    @Test
    void pendingReconciliationCannotOverdrawBalance() throws SQLException {
        try (Connection c = dataSource.getConnection(); var s = c.createStatement()) {
            s.executeUpdate("update fee_structures set amount=10");
        }
        DemandView demand = service.createDemand(operator(), "demand-key-pending-boundary",
                new DemandCommand(INSTITUTION, STUDENT, TERM, new BigDecimal("10.00"), BigDecimal.ZERO,
                        "2026-09-08", "fee"));
        service.pay(student(), "payment-key-pending-boundary", new PaymentCommand(INSTITUTION, demand.demandId(),
                new BigDecimal("10.00"), "PENDING", "provider-pending-boundary", "awaiting"));
        service.pay(student(), "payment-key-collected-boundary", new PaymentCommand(INSTITUTION, demand.demandId(),
                new BigDecimal("10.00"), "SUCCESS", "provider-collected-boundary", "collect"));
        assertThrows(FinanceException.class, () -> service.callback(callback(), "callback-key-pending-boundary",
                new CallbackCommand(INSTITUTION, demand.demandId(), new BigDecimal("10.00"),
                        "provider-pending-boundary", "RECONCILED", "overdraw")));
    }

    @Test
    void successFailureAndProviderRetriesAreSafe() throws SQLException {
        DemandView demand = service.createDemand(operator(), "demand-key-3", demand("2026-09-02", BigDecimal.ZERO));
        PaymentCommand success = new PaymentCommand(INSTITUTION, demand.demandId(), new BigDecimal("25.00"),
                "SUCCESS", "provider-1", "student payment");
        PaymentView first = service.pay(student(), "payment-key-1", success);
        PaymentView retryByKey = service.pay(student(), "payment-key-1", success);
        PaymentView retryByProvider = service.callback(callback(), "callback-key-1", new CallbackCommand(INSTITUTION,
                demand.demandId(), new BigDecimal("25.00"), "provider-1", "SUCCESS", "provider callback"));
        PaymentView reconciledSuccess = service.callback(callback(), "callback-key-reconcile-success",
                new CallbackCommand(INSTITUTION, demand.demandId(), new BigDecimal("25.00"), "provider-1",
                        "RECONCILED", "ledger confirmed"));
        PaymentView reconciledRetry = service.callback(callback(), "callback-key-reconcile-success",
                new CallbackCommand(INSTITUTION, demand.demandId(), new BigDecimal("25.00"), "provider-1",
                        "RECONCILED", "ledger confirmed"));

        assertEquals("SUCCEEDED", first.status());
        assertTrue(retryByKey.duplicate());
        assertTrue(retryByProvider.duplicate());
        assertEquals("RECONCILED", reconciledSuccess.status());
        assertTrue(reconciledRetry.duplicate());

        PaymentView pending = service.pay(student(), "payment-key-pending", new PaymentCommand(INSTITUTION,
                demand.demandId(), new BigDecimal("15.00"), "PENDING", "provider-pending", "awaiting bank"));
        PaymentView reconciled = service.callback(callback(), "callback-key-reconcile", new CallbackCommand(INSTITUTION,
                demand.demandId(), new BigDecimal("15.00"), "provider-pending", "RECONCILED", "bank confirmed"));
        assertEquals("PENDING", pending.status());
        assertEquals("RECONCILED", reconciled.status());

        PaymentView failed = service.pay(student(), "payment-key-2", new PaymentCommand(INSTITUTION,
                demand.demandId(), new BigDecimal("10.00"), "FAIL", "provider-2", "declined"));
        assertEquals("FAILED", failed.status());
        assertThrows(FinanceException.class, () -> service.callback(callback(), "callback-key-2",
                new CallbackCommand(INSTITUTION, demand.demandId(), new BigDecimal("26.00"), "provider-1",
                        "SUCCESS", "provider conflict")));

        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement();
             var rows = statement.executeQuery("select outstanding,status from demands where demand_id='"
                     + demand.demandId() + "'")) {
            assertTrue(rows.next());
            assertEquals(new BigDecimal("60.00"), rows.getBigDecimal(1));
            assertEquals("OUTSTANDING", rows.getString(2));
        }
    }

    @Test
    void manualReceiptReconcilesOnceWithoutProviderCall() throws SQLException {
        DemandView demand = service.createDemand(operator(), "manual-receipt-demand", demand("2026-09-10", BigDecimal.ZERO));
        PaymentView receipt = service.recordManualReceipt(operator(), "manual-receipt-key",
                new ReceiptCommand(INSTITUTION, demand.demandId(), new BigDecimal("100.00"), "cash desk"));
        PaymentView duplicate = service.recordManualReceipt(operator(), "manual-receipt-key",
                new ReceiptCommand(INSTITUTION, demand.demandId(), new BigDecimal("100.00"), "cash desk"));

        assertEquals("RECONCILED", receipt.status());
        assertTrue(duplicate.duplicate());
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement();
             var rows = statement.executeQuery("select outstanding,status from demands where demand_id='"
                     + demand.demandId() + "'")) {
            assertTrue(rows.next());
            assertEquals(new BigDecimal("0.00"), rows.getBigDecimal(1));
            assertEquals("PAID", rows.getString(2));
        }
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement();
             var rows = statement.executeQuery("select count(*) from receipts where demand_id='"
                     + demand.demandId() + "'")) {
            assertTrue(rows.next());
            assertEquals(1, rows.getInt(1));
        }
    }

    @Test
    void assessmentRejectsMissingExpiredAndAmbiguousEligibility() throws SQLException {
        try (Connection c = dataSource.getConnection(); var s = c.createStatement()) {
            s.executeUpdate("update finance_student_eligibility set valid_until=now()-interval '1 second'");
        }
        assertThrows(FinanceException.class, () -> service.createDemand(operator(), "expired-student", demand("2026-09-01", BigDecimal.ZERO)));
        try (Connection c = dataSource.getConnection(); var s = c.createStatement()) {
            s.executeUpdate("update finance_student_eligibility set valid_until=now()+interval '1 day'");
        }
        service.createFeeStructure(operator(), "ambiguous-structure", new FeeStructureCommand(INSTITUTION, TERM,
                "Second", new BigDecimal("100.00"), "setup"));
        assertThrows(FinanceException.class, () -> service.createDemand(operator(), "ambiguous-demand", demand("2026-09-01", BigDecimal.ZERO)));
    }

    @Test
    void callbackKeysBindIntentAndLateSuccessPreservesReconciliation() throws SQLException {
        DemandView demand = service.createDemand(operator(), "callback-integrity-demand", demand("2026-09-01", BigDecimal.ZERO));
        service.pay(student(), "callback-integrity-payment", new PaymentCommand(INSTITUTION, demand.demandId(),
                new BigDecimal("10.00"), "PENDING", "callback-integrity-provider", "pending"));
        service.pay(student(), "alternate-command-key", new PaymentCommand(INSTITUTION, demand.demandId(),
                new BigDecimal("10.00"), "PENDING", "callback-integrity-provider", "retry"));
        assertThrows(FinanceException.class, () -> service.pay(student(), "alternate-command-key",
                new PaymentCommand(INSTITUTION, demand.demandId(), BigDecimal.ONE, "PENDING", "different-provider", "changed")));
        CallbackCommand collected = new CallbackCommand(INSTITUTION, demand.demandId(), new BigDecimal("10.0"),
                "callback-integrity-provider", "SUCCESS", "collected");
        assertEquals("SUCCEEDED", service.callback(callback(), "callback-integrity-key", collected).status());
        assertTrue(service.callback(callback(), "callback-integrity-key", collected).duplicate());
        assertThrows(FinanceException.class, () -> service.callback(callback(), "callback-integrity-key",
                new CallbackCommand(INSTITUTION, demand.demandId(), new BigDecimal("11.00"), "other-provider", "SUCCESS", "conflict")));
        service.callback(callback(), "callback-integrity-reconcile", new CallbackCommand(INSTITUTION, demand.demandId(),
                new BigDecimal("10.00"), "callback-integrity-provider", "RECONCILED", "reconcile"));
        assertEquals("RECONCILED", service.callback(callback(), "callback-integrity-late", collected).status());
        Authentication other = Authentication.build("other", List.of("student"), Map.of("iss", "https://issuer.test",
                "sub", "other", "aud", "finance", "institution_id", INSTITUTION.toString(), "student_id", UUID.randomUUID().toString()));
        assertThrows(FinanceException.class, () -> service.pay(other, "other-student-key", new PaymentCommand(INSTITUTION,
                demand.demandId(), BigDecimal.ONE, "SUCCESS", "other-student-provider", "pay")));
        try (Connection c = dataSource.getConnection(); var s = c.createStatement(); var r = s.executeQuery("select count(*) from receipts")) {
            assertTrue(r.next()); assertEquals(1, r.getInt(1));
        }
    }

    @Test
    void outboxRetriesRecoverAndEventuallyQuarantine() throws SQLException {
        assertEquals(0, service.deliverOutbox((id, institution, demand, action, correlation, trace) -> { throw new IllegalStateException("synthetic outage"); }));
        assertEquals(1.0, metrics.get("finance.outbox.retry").counter().count());
        assertEquals(1, auditCount("RETRY"));
        makeOutboxAvailable();
        new FinanceAccountingDelivery(service, dataSource).deliver();
        assertEquals(1.0, metrics.get("finance.outbox.delivered").counter().count());
        assertEquals(1, accountingProjectionCount());
        assertEquals(0, service.deliverOutbox((id, institution, demand, action, correlation, trace) -> { throw new AssertionError("must not redeliver"); }));
        assertEquals(1, accountingProjectionCount());
        service.createDemand(operator(), "outbox-demand", demand("2026-09-01", BigDecimal.ZERO));
        for (int attempt = 0; attempt < 3; attempt++) {
            makeOutboxAvailable();
            service.deliverOutbox((id, institution, demand, action, correlation, trace) -> { throw new IllegalStateException("synthetic outage"); });
        }
        assertEquals(1.0, metrics.get("finance.outbox.dlq").counter().count());
        assertEquals(1, auditCount("DLQ"));
        try (Connection c = dataSource.getConnection(); var s = c.createStatement(); var r = s.executeQuery("select count(*) from finance_outbox where status='DLQ'")) {
            assertTrue(r.next()); assertEquals(1, r.getInt(1));
        }
        UUID poisoned;
        try (Connection c = dataSource.getConnection(); var s = c.createStatement(); var r = s.executeQuery("select event_id from finance_outbox where status='DLQ'")) {
            assertTrue(r.next()); poisoned = r.getObject(1, UUID.class);
        }
        assertThrows(FinanceException.class, () -> service.replayOutbox(student(), INSTITUTION, poisoned, "retry"));
        assertThrows(FinanceException.class, () -> service.replayOutbox(operator(), UUID.randomUUID(), poisoned, "retry"));
        service.replayOutbox(operator(), INSTITUTION, poisoned, "dependency recovered");
        new FinanceAccountingDelivery(service, dataSource).deliver();
        assertThrows(FinanceException.class, () -> service.replayOutbox(operator(), INSTITUTION, poisoned, "already delivered"));
        assertThrows(FinanceException.class, () -> service.deliverOutbox(null));
    }

    @Test
    void accountingProjectionPreservesTraceContext() throws SQLException {
        DemandView demand = service.createDemand(operator(), "accounting-trace-demand",
                demand("2026-09-20", BigDecimal.ZERO));
        UUID correlation = UUID.randomUUID();
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        service.pay(student(), "accounting-trace-payment", new PaymentCommand(INSTITUTION, demand.demandId(),
                new BigDecimal("10.00"), "SUCCESS", "accounting-trace-provider", "collect"), correlation, traceparent);

        new FinanceAccountingDelivery(service, dataSource).deliver();
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement(
                     "select correlation_id, traceparent from finance_accounting_projection where demand_id=? and action='PAYMENT_SUCCEEDED'")) {
            statement.setObject(1, demand.demandId());
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(correlation, rows.getObject("correlation_id", UUID.class));
                assertEquals(traceparent, rows.getString("traceparent"));
            }
        }
    }

    private int accountingProjectionCount() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("select count(*) from finance_accounting_projection")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    private int auditCount(String outcome) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("select count(*) from finance_audit where action like 'ACCOUNTING_DELIVERY_%' and outcome=?")) {
            statement.setString(1, outcome);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getInt(1);
            }
        }
    }

    private void makeOutboxAvailable() throws SQLException {
        try (Connection c = dataSource.getConnection(); var s = c.createStatement()) {
            s.executeUpdate("update finance_outbox set available_at=now()-interval '1 second'");
        }
    }

    @Test
    void fractionalCentsAndOversizedMoneyFailBeforeStorage() {
        for (String amount : List.of("0.001", "10000000000000000")) {
            assertThrows(FinanceException.class, () -> service.pay(student(), "invalid-money-key",
                    new PaymentCommand(INSTITUTION, DEMAND, new BigDecimal(amount), "SUCCESS", "invalid-money", "pay")));
        }
    }

    @Test
    void malformedDatesAndMissingTenantAreRejected() {
        assertThrows(FinanceException.class, () -> service.createDemand(operator(), "demand-key-4",
                demand("not-a-date", BigDecimal.ZERO)));
        assertThrows(FinanceException.class, () -> service.createDemand(null, "demand-key-5",
                demand("2026-09-03", BigDecimal.ZERO)));
        assertThrows(FinanceException.class, () -> service.createDemand(operator(), "short", demand("2026-09-03", BigDecimal.ZERO)));
        assertThrows(FinanceException.class, () -> service.createFeeStructure(operator(), "fee-key-2", null));
        assertThrows(FinanceException.class, () -> service.createFeeStructure(operator(), "fee-key-3",
                new FeeStructureCommand(INSTITUTION, TERM, "", new BigDecimal("10.00"), "setup")));
        assertThrows(FinanceException.class, () -> service.createInstalment(operator(), "instalment-key-2", null));
        assertThrows(FinanceException.class, () -> service.createInstalment(operator(), "instalment-key-3",
                new InstalmentCommand(INSTITUTION, DEMAND, new BigDecimal("10.00"), "bad-date", "schedule")));
        assertThrows(FinanceException.class, () -> service.pay(student(), "payment-key-bad", new PaymentCommand(
                INSTITUTION, DEMAND, new BigDecimal("10.00"), "UNKNOWN", "provider-bad", "bad")));
        assertThrows(FinanceException.class, () -> service.callback(callback(), "callback-key-bad", new CallbackCommand(
                INSTITUTION, DEMAND, new BigDecimal("10.00"), "provider-bad", "UNKNOWN", "bad")));
    }

    @Test
    void providerRetriesCannotChangePaymentIntentOrReverseCollectedMoney() {
        DemandView demand = service.createDemand(operator(), "retry-boundary-demand", demand("2026-09-01", BigDecimal.ZERO));
        PaymentCommand pending = new PaymentCommand(INSTITUTION, demand.demandId(), new BigDecimal("100.00"),
                "PENDING", "retry-boundary-provider", "pending");
        service.pay(student(), "retry-boundary-payment", pending);
        assertTrue(service.pay(student(), "retry-boundary-provider-retry", pending).duplicate());
        assertThrows(FinanceException.class, () -> service.pay(student(), "retry-boundary-payment",
                new PaymentCommand(INSTITUTION, demand.demandId(), BigDecimal.ONE, "PENDING", "other", "changed")));
        assertEquals("SUCCEEDED", service.callback(callback(), "retry-boundary-success",
                new CallbackCommand(INSTITUTION, demand.demandId(), new BigDecimal("100.00"),
                        "retry-boundary-provider", "SUCCESS", "collected")).status());
        assertThrows(FinanceException.class, () -> service.callback(callback(), "retry-boundary-reversal",
                new CallbackCommand(INSTITUTION, demand.demandId(), new BigDecimal("100.00"),
                        "retry-boundary-provider", "FAIL", "invalid reversal")));
    }

    @Test
    void failedPendingPaymentDoesNotCollectMoneyAndNewCallbackCanCollect() {
        DemandView demand = service.createDemand(operator(), "pending-failure-demand", demand("2026-09-01", BigDecimal.ZERO));
        service.pay(student(), "pending-failure-payment", new PaymentCommand(INSTITUTION, demand.demandId(),
                BigDecimal.TEN, "PENDING", "pending-failure-provider", "pending"));
        assertEquals("FAILED", service.callback(callback(), "pending-failure-callback",
                new CallbackCommand(INSTITUTION, demand.demandId(), BigDecimal.TEN,
                        "pending-failure-provider", "FAIL", "declined")).status());
        assertEquals("SUCCEEDED", service.callback(callback(), "fresh-provider-callback",
                new CallbackCommand(INSTITUTION, demand.demandId(), new BigDecimal("100.00"),
                        "fresh-provider-reference", "SUCCESS", "collected")).status());
    }

    private static DemandCommand demand(String dueDate, BigDecimal concession) {
        return new DemandCommand(INSTITUTION, STUDENT, TERM, new BigDecimal("100.00"), concession, dueDate,
                "fee assessment");
    }

    private static Authentication operator() {
        return Authentication.build("operator", List.of("finance.operator"), Map.of(
                "iss", "https://issuer.test", "sub", "operator", "aud", "finance", "institution_id", INSTITUTION.toString(), "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", "authenticator-backed"));
    }

    private static Authentication callback() {
        return Authentication.build("adapter", List.of("finance.callback"), Map.of("iss", "https://issuer.test",
                "sub", "adapter", "aud", "finance", "institution_id", INSTITUTION.toString(), "payment_adapter", "local"));
    }

    private static Authentication student() {
        return Authentication.build("student", List.of("student"), Map.of("iss", "https://issuer.test", "sub", "student", "aud", "finance", "institution_id", INSTITUTION.toString(), "student_id", STUDENT.toString()));
    }
}
