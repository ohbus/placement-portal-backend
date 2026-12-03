package com.subhrodip.placementportal.finance;

import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;

@Singleton
public final class FinanceService {
    private static final Logger LOG = LoggerFactory.getLogger(FinanceService.class);
    private final DataSource dataSource;
    private final FinanceAuthorization authorization;
    private final MeterRegistry metrics;

    public FinanceService(DataSource dataSource, FinanceAuthorization authorization, MeterRegistry metrics) {
        this.dataSource = dataSource;
        this.authorization = authorization;
        this.metrics = metrics;
    }

    public FeeStructureView createFeeStructure(Authentication authentication, String key,
                                               FeeStructureCommand command) {
        if (command == null || command.institutionId() == null || command.academicTermId() == null
                || command.name() == null || command.name().isBlank() || !validMoney(command.amount()) || key == null || key.length() < 8 || key.length() > 128) {
            throw new FinanceException(FinanceError.INVALID_REQUEST);
        }
        authorization.requireOperator(authentication, command.institutionId(), command.reason());
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                FeeStructureView prior = findFeeStructureByKey(connection, command.institutionId(), key);
                String intent = intent(command.academicTermId(), command.name(), command.amount());
                if (prior != null) {
                    ensureFeeStructureIntent(connection, command.institutionId(), key, intent);
                    connection.commit();
                    return new FeeStructureView(prior.feeStructureId(), prior.institutionId(), prior.academicTermId(),
                            prior.name(), prior.amount(), true);
                }
                UUID id = UUID.randomUUID();
                try (PreparedStatement statement = connection.prepareStatement(
                        "insert into fee_structures(fee_structure_id,institution_id,academic_term_id,name,amount," +
                                "idempotency_key,intent_hash,created_at) values (?,?,?,?,?,?,?,now())")) {
                    statement.setObject(1, id); statement.setObject(2, command.institutionId());
                    statement.setObject(3, command.academicTermId()); statement.setString(4, command.name());
                    statement.setBigDecimal(5, command.amount()); statement.setString(6, key);
                    statement.setString(7, intent); statement.executeUpdate();
                }
                audit(connection, null, command.institutionId(), "FEE_STRUCTURE_CREATED", "SUCCESS", authentication.getName(), command.reason());
                connection.commit();
                return new FeeStructureView(id, command.institutionId(), command.academicTermId(), command.name(),
                        command.amount(), false);
            } catch (RuntimeException | SQLException exception) {
                rollback(connection);
                if (exception instanceof FinanceException financeException) {
                    throw financeException;
                }
                throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
            }
        } catch (SQLException exception) {
            throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
        }
    }

    public InstalmentView createInstalment(Authentication authentication, String key, InstalmentCommand command) {
        if (command == null || command.institutionId() == null || command.demandId() == null
                || !validMoney(command.amount()) || command.dueDate() == null
                || command.dueDate().isBlank() || key == null || key.length() < 8 || key.length() > 128) {
            throw new FinanceException(FinanceError.INVALID_REQUEST);
        }
        try {
            LocalDate.parse(command.dueDate());
        } catch (DateTimeParseException exception) {
            throw new FinanceException(FinanceError.INVALID_REQUEST);
        }
        authorization.requireOperator(authentication, command.institutionId(), command.reason());
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                DemandRow demand = demand(connection, command.institutionId(), command.demandId());
                if (demand == null) {
                    throw new FinanceException(FinanceError.INVALID_REQUEST);
                }
                InstalmentView prior = findInstalmentByKey(connection, command.institutionId(), key);
                String intent = intent(command.demandId(), command.amount(), command.dueDate());
                if (prior != null) {
                    ensureInstalmentIntent(connection, command.institutionId(), key, intent);
                    connection.commit();
                    return new InstalmentView(prior.instalmentId(), prior.institutionId(), prior.demandId(),
                            prior.amount(), prior.dueDate(), prior.status(), true);
                }
                BigDecimal scheduled = scheduledInstalments(connection, command.institutionId(), command.demandId());
                if (command.amount().compareTo(demand.outstanding().subtract(scheduled)) > 0) {
                    throw new FinanceException(FinanceError.INVALID_REQUEST);
                }
                UUID id = UUID.randomUUID();
                try (PreparedStatement statement = connection.prepareStatement(
                        "insert into instalments(instalment_id,institution_id,demand_id,amount,due_date,status," +
                                "idempotency_key,intent_hash,created_at) values (?,?,?,?,?,?,?,?,now())")) {
                    statement.setObject(1, id); statement.setObject(2, command.institutionId());
                    statement.setObject(3, command.demandId()); statement.setBigDecimal(4, command.amount());
                    statement.setObject(5, Date.valueOf(command.dueDate())); statement.setString(6, "DUE");
                    statement.setString(7, key); statement.setString(8, intent); statement.executeUpdate();
                }
                audit(connection, command.demandId(), command.institutionId(), "INSTALMENT_CREATED", "SUCCESS", authentication.getName(), command.reason());
                connection.commit();
                return new InstalmentView(id, command.institutionId(), command.demandId(), command.amount(),
                        command.dueDate(), "DUE", false);
            } catch (RuntimeException | SQLException exception) {
                rollback(connection);
                if (exception instanceof FinanceException financeException) {
                    throw financeException;
                }
                throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
            }
        } catch (SQLException exception) {
            throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
        }
    }

    public DemandView createDemand(Authentication authentication, String key, DemandCommand command) {
        validateDemand(command, key);
        authorization.requireOperator(authentication, command.institutionId(), command.reason());
        BigDecimal concession = command.concession() == null ? BigDecimal.ZERO : command.concession();
        if (concession.stripTrailingZeros().scale() > 2 || concession.precision() > 18 || concession.signum() < 0 || concession.compareTo(command.amount()) > 0) {
            throw new FinanceException(FinanceError.CONCESSION_INVALID);
        }
        BigDecimal outstanding = command.amount().subtract(concession);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                DemandView prior = findDemandByKey(connection, command.institutionId(), key);
                String intent = intent(command.amount(), concession, command.studentId(), command.academicTermId(),
                        command.dueDate());
                if (prior != null) {
                    ensureIntent(connection, command.institutionId(), key, intent);
                    connection.commit();
                    return new DemandView(prior.demandId(), prior.institutionId(), prior.studentId(),
                            prior.academicTermId(), prior.amount(), prior.concession(), prior.outstanding(),
                            prior.dueDate(), prior.status(), true);
                }
                UUID feeStructureId = validateAssessment(connection, command);
                UUID demandId = UUID.randomUUID();
                insertDemand(connection, demandId, command, concession, outstanding, key, intent);
                try (PreparedStatement reference = connection.prepareStatement("update demands set fee_structure_id=? where demand_id=?")) {
                    reference.setObject(1, feeStructureId); reference.setObject(2, demandId); reference.executeUpdate();
                }
                audit(connection, demandId, command.institutionId(), "DEMAND_CREATED", "SUCCESS", authentication.getName(), command.reason());
                connection.commit();
                return new DemandView(demandId, command.institutionId(), command.studentId(), command.academicTermId(),
                        command.amount(), concession, outstanding, command.dueDate(), "OUTSTANDING", false);
            } catch (RuntimeException | SQLException exception) {
                rollback(connection);
                if (exception instanceof FinanceException financeException) {
                    throw financeException;
                }
                throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
            }
        } catch (SQLException exception) {
            throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
        }
    }

    public Map<String, Object> setEligibility(Authentication authentication, String key,
                                                         EligibilityCommand command) {
        if (command == null || command.institutionId() == null || command.academicTermId() == null
                || command.studentId() == null || command.reason() == null || command.reason().isBlank()
                || command.reason().length() > 1024 || key == null || key.length() < 8 || key.length() > 128
                || command.validUntil() == null || command.validUntil().isBlank()) {
            throw new FinanceException(FinanceError.INVALID_REQUEST);
        }
        LocalDate validUntil;
        try {
            validUntil = LocalDate.parse(command.validUntil());
        } catch (DateTimeParseException invalid) {
            throw new FinanceException(FinanceError.INVALID_REQUEST);
        }
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (!validUntil.isAfter(today) || validUntil.isAfter(today.plusYears(1))) {
            throw new FinanceException(FinanceError.INVALID_REQUEST);
        }
        authorization.requireOperator(authentication, command.institutionId(), command.reason());
        String intent = intent(command.academicTermId(), command.studentId(), command.eligible(), validUntil);
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement prior = connection.prepareStatement(
                        "select intent_hash from finance_eligibility_commands where institution_id=? and idempotency_key=?")) {
                    prior.setObject(1, command.institutionId()); prior.setString(2, key);
                    try (ResultSet result = prior.executeQuery()) {
                        if (result.next()) {
                            if (!intent.equals(result.getString(1))) throw new FinanceException(FinanceError.IDEMPOTENCY_CONFLICT);
                            connection.commit();
                            return Map.of("status", "DUPLICATE", "studentId", command.studentId());
                        }
                    }
                }
                try (PreparedStatement insert = connection.prepareStatement(
                        "insert into finance_eligibility_commands(institution_id,idempotency_key,intent_hash) values (?,?,?)")) {
                    insert.setObject(1, command.institutionId()); insert.setString(2, key); insert.setString(3, intent); insert.executeUpdate();
                }
                try (PreparedStatement update = connection.prepareStatement(
                        "insert into finance_student_eligibility(institution_id,academic_term_id,student_id,eligible,valid_until) values (?,?,?,?,?) "
                                + "on conflict (institution_id,academic_term_id,student_id) do update set eligible=excluded.eligible,valid_until=excluded.valid_until")) {
                    update.setObject(1, command.institutionId()); update.setObject(2, command.academicTermId());
                    update.setObject(3, command.studentId()); update.setBoolean(4, command.eligible());
                    update.setTimestamp(5, Timestamp.valueOf(validUntil.atStartOfDay())); update.executeUpdate();
                }
                audit(connection, null, command.institutionId(), "STUDENT_ELIGIBILITY_SET", "SUCCESS",
                        authentication.getName(), command.reason());
                connection.commit();
                return Map.of("status", "APPLIED", "studentId", command.studentId(), "eligible", command.eligible());
            } catch (RuntimeException | SQLException failure) {
                rollback(connection);
                if (failure instanceof FinanceException finance) throw finance;
                throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
            }
        } catch (SQLException failure) {
            throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
        }
    }

    public PaymentView pay(Authentication authentication, String key, PaymentCommand command) {
        return pay(authentication, key, command, null, null);
    }

    public PaymentView pay(Authentication authentication, String key, PaymentCommand command,
                            UUID correlationId, String traceparent) {
        validatePayment(command, key);
        validateTraceContext(correlationId, traceparent);
        authorization.requireInstitution(authentication, command.institutionId());
        if (!validOutcome(command.outcome())) {
            throw new FinanceException(FinanceError.INVALID_REQUEST);
        }
        return payment(authentication, key, command.institutionId(), command.demandId(), command.amount(),
                command.providerReference(), command.outcome(), command.reason(), false, false,
                correlationId, traceparent);
    }

    public PaymentView callback(Authentication authentication, String key, CallbackCommand command) {
        return callback(authentication, key, command, null, null);
    }

    public PaymentView callback(Authentication authentication, String key, CallbackCommand command,
                                UUID correlationId, String traceparent) {
        validateCallback(command, key);
        validateTraceContext(correlationId, traceparent);
        authorization.requireCallback(authentication, command.institutionId());
        return payment(authentication, key, command.institutionId(), command.demandId(), command.amount(),
                command.providerReference(), command.outcome(), command.reason(), true, false, correlationId, traceparent);
    }

    public PaymentView recordManualReceipt(Authentication authentication, String key, ReceiptCommand command) {
        return recordManualReceipt(authentication, key, command, null, null);
    }

    public PaymentView recordManualReceipt(Authentication authentication, String key, ReceiptCommand command,
                                           UUID correlationId, String traceparent) {
        validateReceipt(command, key);
        validateTraceContext(correlationId, traceparent);
        authorization.requireOperator(authentication, command.institutionId(), command.reason());
        return payment(authentication, key, command.institutionId(), command.demandId(), command.amount(),
                "manual:" + key, "RECONCILED", command.reason(), false, true, correlationId, traceparent);
    }

    private PaymentView payment(Authentication authentication, String key, UUID institutionId, UUID demandId,
                                BigDecimal amount, String providerReference, String outcome, String reason,
                                boolean callback, boolean operatorPayment, UUID correlationId, String traceparent) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                DemandRow demand = demand(connection, institutionId, demandId);
                if (demand == null) {
                    throw new FinanceException(FinanceError.NOT_FOUND);
                }
                if (!callback && !operatorPayment) {
                    authorization.requirePaymentActor(authentication, institutionId, demand.studentId(), reason);
                }
                PaymentView prior = findRequestByKey(connection, institutionId, key, callback);
                String intent = intent(amount, providerReference, demandId, outcome);
                if (prior != null) {
                    ensureRequestIntent(connection, institutionId, key, intent, callback);
                    connection.commit();
                    logPayment(prior, correlationId, traceparent);
                    return new PaymentView(prior.paymentId(), prior.demandId(), prior.institutionId(), prior.amount(),
                            prior.providerReference(), prior.status(), true);
                }
                PaymentView byProvider = findPaymentByProvider(connection, institutionId, providerReference);
                if (byProvider != null) {
                    String desiredStatus = paymentStatus(outcome);
                    if (byProvider.amount().compareTo(amount) != 0 || !byProvider.demandId().equals(demandId)) {
                        quarantine(connection, institutionId, demandId, providerReference, amount);
                        audit(connection, demandId, institutionId, "CALLBACK_QUARANTINED", "CONFLICT", authentication.getName(), reason, correlationId, traceparent);
                        connection.commit();
                        throw new FinanceException(FinanceError.QUARANTINED);
                    }
                    if ("RECONCILED".equals(desiredStatus) && "SUCCEEDED".equals(byProvider.status())) {
                        updatePaymentStatus(connection, byProvider.paymentId(), desiredStatus);
                        audit(connection, demandId, institutionId, "PAYMENT_RECONCILED", "SUCCESS", authentication.getName(), reason, correlationId, traceparent);
                        recordRequest(connection, institutionId, key, intent, byProvider.paymentId(), callback);
                        connection.commit();
                        logPayment(new PaymentView(byProvider.paymentId(), demandId, institutionId, amount,
                                providerReference, desiredStatus, false), correlationId, traceparent);
                        return new PaymentView(byProvider.paymentId(), demandId, institutionId, amount,
                                providerReference, desiredStatus, false);
                    }
                    if (byProvider.status().equals(desiredStatus)
                            || ("RECONCILED".equals(byProvider.status()) && "SUCCEEDED".equals(desiredStatus))) {
                        recordRequest(connection, institutionId, key, intent, byProvider.paymentId(), callback);
                        connection.commit();
                        logPayment(new PaymentView(byProvider.paymentId(), byProvider.demandId(), byProvider.institutionId(),
                                byProvider.amount(), byProvider.providerReference(), byProvider.status(), true),
                                correlationId, traceparent);
                        return new PaymentView(byProvider.paymentId(), byProvider.demandId(), byProvider.institutionId(),
                                byProvider.amount(), byProvider.providerReference(), byProvider.status(), true);
                    }
                    if ("PENDING".equals(byProvider.status())
                            && ("RECONCILED".equals(desiredStatus) || "SUCCEEDED".equals(desiredStatus)
                            || "FAILED".equals(desiredStatus))) {
                        if (isCollected(desiredStatus) && amount.compareTo(demand.outstanding()) > 0) {
                            throw new FinanceException(FinanceError.INVALID_REQUEST);
                        }
                        updatePaymentStatus(connection, byProvider.paymentId(), desiredStatus);
                        if (isCollected(desiredStatus)) {
                            BigDecimal remaining = demand.outstanding().subtract(amount);
                            updateDemand(connection, demandId, remaining, remaining.signum() == 0 ? "PAID" : "OUTSTANDING");
                            insertReceipt(connection, byProvider.paymentId(), institutionId, demandId, amount);
                        }
                        audit(connection, demandId, institutionId, "PAYMENT_RECONCILED", "SUCCESS", authentication.getName(), reason, correlationId, traceparent);
                        recordRequest(connection, institutionId, key, intent, byProvider.paymentId(), callback);
                        connection.commit();
                        logPayment(new PaymentView(byProvider.paymentId(), demandId, institutionId, amount,
                                providerReference, desiredStatus, false), correlationId, traceparent);
                        return new PaymentView(byProvider.paymentId(), demandId, institutionId, amount,
                                providerReference, desiredStatus, false);
                    }
                    quarantine(connection, institutionId, demandId, providerReference, amount);
                        audit(connection, demandId, institutionId, "CALLBACK_QUARANTINED", "CONFLICT", authentication.getName(), reason, correlationId, traceparent);
                    connection.commit();
                    throw new FinanceException(FinanceError.QUARANTINED);
                }
                UUID paymentId = UUID.randomUUID();
                String status = paymentStatus(outcome);
                insertPayment(connection, paymentId, institutionId, demandId, amount, providerReference, status,
                        callback ? intent("callback", key) : key, intent);
                if (isCollected(status)) {
                    if (amount.compareTo(demand.outstanding()) > 0) {
                        throw new FinanceException(FinanceError.INVALID_REQUEST);
                    }
                    BigDecimal remaining = demand.outstanding().subtract(amount);
                    updateDemand(connection, demandId, remaining, remaining.signum() == 0 ? "PAID" : "OUTSTANDING");
                    insertReceipt(connection, paymentId, institutionId, demandId, amount);
                }
                audit(connection, demandId, institutionId, "PAYMENT_" + status, "SUCCESS", authentication.getName(), reason, correlationId, traceparent);
                recordRequest(connection, institutionId, key, intent, paymentId, callback);
                connection.commit();
                metrics.counter("finance.payments", "status", status).increment();
                logPayment(new PaymentView(paymentId, demandId, institutionId, amount, providerReference, status, false),
                        correlationId, traceparent);
                return new PaymentView(paymentId, demandId, institutionId, amount, providerReference, status, false);
            } catch (RuntimeException | SQLException exception) {
                rollback(connection);
                if (exception instanceof FinanceException financeException) {
                    throw financeException;
                }
                throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
            }
        } catch (SQLException exception) {
            throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
        }
    }

    private static void logPayment(PaymentView payment, UUID correlationId, String traceparent) {
        LOG.info(FinanceStructuredLog.payment(payment.status(), payment.institutionId(), payment.demandId(),
                payment.paymentId(), correlationId, traceparent));
    }

    private static void validateDemand(DemandCommand command, String key) {
        if (command == null || command.institutionId() == null || command.studentId() == null
                || command.academicTermId() == null || !validMoney(command.amount())
                || command.dueDate() == null || command.dueDate().isBlank() || key == null || key.length() < 8 || key.length() > 128) {
            throw new FinanceException(FinanceError.INVALID_REQUEST);
        }
        try {
            LocalDate.parse(command.dueDate());
        } catch (DateTimeParseException exception) {
            throw new FinanceException(FinanceError.INVALID_REQUEST);
        }
    }

    private static void validatePayment(PaymentCommand command, String key) {
        if (command == null || command.institutionId() == null || command.demandId() == null
                || !validMoney(command.amount())
                || command.providerReference() == null || command.providerReference().isBlank() || command.providerReference().length() > 256
                || command.reason() == null || command.reason().isBlank() || command.reason().length() > 1024
                || key == null || key.length() < 8 || key.length() > 128) {
            throw new FinanceException(FinanceError.INVALID_REQUEST);
        }
    }

    private static void validateCallback(CallbackCommand command, String key) {
        if (command == null || command.institutionId() == null || command.demandId() == null
                || !validMoney(command.amount())
                || command.providerReference() == null || command.providerReference().isBlank() || command.providerReference().length() > 256
                || command.reason() == null || command.reason().isBlank() || command.reason().length() > 1024
                || key == null || key.length() < 8 || key.length() > 128 || !validOutcome(command.outcome())) {
            throw new FinanceException(FinanceError.INVALID_REQUEST);
        }
    }

    private static void validateReceipt(ReceiptCommand command, String key) {
        if (command == null || command.institutionId() == null || command.demandId() == null
                || !validMoney(command.amount()) || command.reason() == null || command.reason().isBlank()
                || command.reason().length() > 1024 || key == null || key.length() < 8 || key.length() > 128) {
            throw new FinanceException(FinanceError.INVALID_REQUEST);
        }
    }

    private static boolean validMoney(BigDecimal value) {
        return value != null && value.signum() > 0 && value.stripTrailingZeros().scale() <= 2
                && value.precision() - value.scale() <= 16;
    }

    private static String intent(Object... values) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(Arrays.deepToString(values).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
        }
    }

    private static boolean validOutcome(String outcome) {
        return "PENDING".equals(outcome) || "SUCCESS".equals(outcome) || "FAIL".equals(outcome)
                || "RECONCILED".equals(outcome);
    }

    private static String paymentStatus(String outcome) {
        return switch (outcome) {
            case "PENDING" -> "PENDING";
            case "RECONCILED" -> "RECONCILED";
            case "SUCCESS" -> "SUCCEEDED";
            default -> "FAILED";
        };
    }

    private static boolean isCollected(String status) {
        return "SUCCEEDED".equals(status) || "RECONCILED".equals(status);
    }

    private static void insertDemand(Connection c, UUID id, DemandCommand command, BigDecimal concession,
                                     BigDecimal outstanding, String key, String intent) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("insert into demands(demand_id,institution_id,student_id,academic_term_id,amount,concession,outstanding,due_date,status,idempotency_key,intent_hash,created_at,updated_at) values (?,?,?,?,?,?,?,?,?,?,?,now(),now())")) {
            s.setObject(1, id); s.setObject(2, command.institutionId()); s.setObject(3, command.studentId());
            s.setObject(4, command.academicTermId()); s.setBigDecimal(5, command.amount()); s.setBigDecimal(6, concession);
            s.setBigDecimal(7, outstanding); s.setObject(8, Date.valueOf(command.dueDate()));
            s.setString(9, "OUTSTANDING"); s.setObject(10, key); s.setString(11, intent); s.executeUpdate();
        }
    }

    private static void insertPayment(Connection c, UUID id, UUID institution, UUID demand, BigDecimal amount,
                                      String reference, String status, String key, String intent) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("insert into payments(payment_id,institution_id,demand_id,amount,provider_reference,status,idempotency_key,intent_hash,created_at,updated_at) values (?,?,?,?,?,?,?,?,now(),now())")) {
            s.setObject(1,id); s.setObject(2,institution); s.setObject(3,demand); s.setBigDecimal(4,amount);
            s.setString(5,reference); s.setString(6,status); s.setString(7,key); s.setString(8,intent); s.executeUpdate();
        }
    }

    private static void insertReceipt(Connection c, UUID payment, UUID institution, UUID demand, BigDecimal amount) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("insert into receipts(receipt_id,payment_id,institution_id,demand_id,amount,created_at) values (?,?,?,?,?,now())")) {
            s.setObject(1,UUID.randomUUID()); s.setObject(2,payment); s.setObject(3,institution); s.setObject(4,demand); s.setBigDecimal(5,amount); s.executeUpdate();
        }
    }

    private static void updateDemand(Connection c, UUID id, BigDecimal remaining, String status) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("update demands set outstanding=?,status=?,updated_at=now() where demand_id=?")) {
            s.setBigDecimal(1,remaining); s.setString(2,status); s.setObject(3,id); s.executeUpdate();
        }
    }

    private static void updatePaymentStatus(Connection c, UUID id, String status) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("update payments set status=?,updated_at=now() where payment_id=?")) {
            s.setString(1, status); s.setObject(2, id); s.executeUpdate();
        }
    }

    private static void quarantine(Connection c, UUID institution, UUID demand, String reference, BigDecimal amount) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("insert into payment_quarantine(quarantine_id,institution_id,demand_id,provider_reference,amount,created_at) values (?,?,?,?,?,now()) on conflict (institution_id,demand_id,provider_reference,amount) do nothing")) {
            s.setObject(1,UUID.randomUUID()); s.setObject(2,institution); s.setObject(3,demand); s.setString(4,reference); s.setBigDecimal(5,amount); s.executeUpdate();
        }
    }

    private static void audit(Connection c, UUID demand, UUID institution, String action, String outcome, String actor, String reason) throws SQLException {
        audit(c, demand, institution, action, outcome, actor, reason, null, null);
    }

    private static void audit(Connection c, UUID demand, UUID institution, String action, String outcome, String actor,
                              String reason, UUID correlationId, String traceparent) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("insert into finance_audit(audit_id,institution_id,demand_id,action,outcome,actor_id,reason,correlation_id,traceparent,created_at) values (?,?,?,?,?,?,?,?,?,now())")) {
            s.setObject(1,UUID.randomUUID()); s.setObject(2,institution); s.setObject(3,demand); s.setString(4,action); s.setString(5,outcome); s.setString(6,actor); s.setString(7,reason);
            s.setObject(8, correlationId); s.setString(9, traceparent); s.executeUpdate();
        }
        try (PreparedStatement s = c.prepareStatement("insert into finance_outbox(event_id,institution_id,demand_id,action,correlation_id,traceparent) values (?,?,?,?,?,?)")) {
            s.setObject(1,UUID.randomUUID()); s.setObject(2,institution); s.setObject(3,demand); s.setString(4,action);
            s.setObject(5, correlationId); s.setString(6, traceparent); s.executeUpdate();
        }
    }

    private static void validateTraceContext(UUID correlationId, String traceparent) {
        if (correlationId == null && (traceparent == null || traceparent.isBlank())) return;
        if (correlationId == null || traceparent == null || !traceparent.matches("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$")) {
            throw new FinanceException(FinanceError.INVALID_REQUEST);
        }
    }

    private static FeeStructureView findFeeStructureByKey(Connection c, UUID institution, String key) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("select fee_structure_id,institution_id,academic_term_id,name,amount " +
                "from fee_structures where institution_id=? and idempotency_key=?")) {
            s.setObject(1, institution); s.setString(2, key);
            try (ResultSet r = s.executeQuery()) {
                return r.next() ? new FeeStructureView(r.getObject(1, UUID.class), r.getObject(2, UUID.class),
                        r.getObject(3, UUID.class), r.getString(4), r.getBigDecimal(5), false) : null;
            }
        }
    }

    private static InstalmentView findInstalmentByKey(Connection c, UUID institution, String key) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("select instalment_id,institution_id,demand_id,amount,due_date,status " +
                "from instalments where institution_id=? and idempotency_key=?")) {
            s.setObject(1, institution); s.setString(2, key);
            try (ResultSet r = s.executeQuery()) {
                return r.next() ? new InstalmentView(r.getObject(1, UUID.class), r.getObject(2, UUID.class),
                        r.getObject(3, UUID.class), r.getBigDecimal(4), r.getDate(5).toString(), r.getString(6), false) : null;
            }
        }
    }

    private static BigDecimal scheduledInstalments(Connection c, UUID institution, UUID demand) throws SQLException {
        try (PreparedStatement s = c.prepareStatement(
                "select coalesce(sum(amount),0) from instalments where institution_id=? and demand_id=?")) {
            s.setObject(1, institution); s.setObject(2, demand);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) {
                    throw new SQLException("missing instalment aggregate");
                }
                return r.getBigDecimal(1);
            }
        }
    }

    private static void ensureFeeStructureIntent(Connection c, UUID institution, String key, String intent)
            throws SQLException {
        try (PreparedStatement s = c.prepareStatement("select intent_hash from fee_structures where institution_id=? and idempotency_key=?")) {
            s.setObject(1, institution); s.setString(2, key);
            try (ResultSet r = s.executeQuery()) {
                if (r.next() && !intent.equals(r.getString(1))) {
                    throw new FinanceException(FinanceError.IDEMPOTENCY_CONFLICT);
                }
            }
        }
    }

    private static void ensureInstalmentIntent(Connection c, UUID institution, String key, String intent)
            throws SQLException {
        try (PreparedStatement s = c.prepareStatement("select intent_hash from instalments where institution_id=? and idempotency_key=?")) {
            s.setObject(1, institution); s.setString(2, key);
            try (ResultSet r = s.executeQuery()) {
                if (r.next() && !intent.equals(r.getString(1))) {
                    throw new FinanceException(FinanceError.IDEMPOTENCY_CONFLICT);
                }
            }
        }
    }

    private static DemandView findDemandByKey(Connection c, UUID institution, String key) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("select demand_id,institution_id,student_id,academic_term_id,amount,concession,outstanding,due_date,status from demands where institution_id=? and idempotency_key=?")) {
            s.setObject(1,institution); s.setString(2,key); try (ResultSet r=s.executeQuery()) { return r.next()?readDemand(r,false):null; }
        }
    }

    private static DemandRow demand(Connection c, UUID institution, UUID id) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("select outstanding,student_id from demands where institution_id=? and demand_id=? for update")) {
            s.setObject(1,institution); s.setObject(2,id); try (ResultSet r=s.executeQuery()) { return r.next()?new DemandRow(r.getBigDecimal(1), r.getObject(2, UUID.class)):null; }
        }
    }

    private static PaymentView findPaymentByProvider(Connection c, UUID institution, String reference) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("select payment_id,demand_id,institution_id,amount,provider_reference,status from payments where institution_id=? and provider_reference=?")) {
            s.setObject(1,institution); s.setString(2,reference); try (ResultSet r=s.executeQuery()) { return r.next()?readPayment(r,true):null; }
        }
    }

    private static DemandView readDemand(ResultSet r, boolean duplicate) throws SQLException {
        return new DemandView(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),r.getObject(4,UUID.class),r.getBigDecimal(5),r.getBigDecimal(6),r.getBigDecimal(7),r.getDate(8).toString(),r.getString(9),duplicate);
    }

    private static PaymentView readPayment(ResultSet r, boolean duplicate) throws SQLException {
        return new PaymentView(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getObject(3,UUID.class),r.getBigDecimal(4),r.getString(5),r.getString(6),duplicate);
    }

    private static void ensureIntent(Connection c, UUID institution, String key, String intent) throws SQLException {
        try (PreparedStatement s=c.prepareStatement("select intent_hash from demands where institution_id=? and idempotency_key=?")) {
            s.setObject(1,institution); s.setString(2,key); try(ResultSet r=s.executeQuery()){ if(r.next() && !intent.equals(r.getString(1))) throw new FinanceException(FinanceError.IDEMPOTENCY_CONFLICT); }
        }
    }

    private static UUID validateAssessment(Connection c, DemandCommand command) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("select f.fee_structure_id,f.amount from fee_structures f join finance_student_eligibility e on e.institution_id=f.institution_id and e.academic_term_id=f.academic_term_id where f.institution_id=? and f.academic_term_id=? and f.active=true and e.student_id=? and e.eligible=true and e.valid_until>now()")) {
            s.setObject(1, command.institutionId()); s.setObject(2, command.academicTermId()); s.setObject(3, command.studentId());
            try (ResultSet r = s.executeQuery()) {
                if (!r.next() || r.getBigDecimal(2).compareTo(command.amount()) != 0) throw new FinanceException(FinanceError.INVALID_REQUEST);
                UUID id = r.getObject(1, UUID.class);
                if (r.next()) throw new FinanceException(FinanceError.INVALID_REQUEST);
                return id;
            }
        }
    }

    private static void recordRequest(Connection c, UUID institution, String key, String intent, UUID payment, boolean callback) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("insert into " + (callback ? "finance_callbacks" : "finance_command_keys") + "(institution_id,idempotency_key,intent_hash,payment_id) values (?,?,?,?)")) {
            s.setObject(1,institution); s.setString(2,key); s.setString(3,intent); s.setObject(4,payment); s.executeUpdate();
        }
    }

    private static PaymentView findRequestByKey(Connection c, UUID institution, String key, boolean callback) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("select p.payment_id,p.demand_id,p.institution_id,p.amount,p.provider_reference,p.status from " + (callback ? "finance_callbacks" : "finance_command_keys") + " c join payments p on p.payment_id=c.payment_id where c.institution_id=? and c.idempotency_key=?")) {
            s.setObject(1,institution); s.setString(2,key); try (ResultSet r=s.executeQuery()) { return r.next()?readPayment(r,true):null; }
        }
    }

    private static void ensureRequestIntent(Connection c, UUID institution, String key, String intent, boolean callback) throws SQLException {
        try (PreparedStatement s = c.prepareStatement("select intent_hash from " + (callback ? "finance_callbacks" : "finance_command_keys") + " where institution_id=? and idempotency_key=?")) {
            s.setObject(1,institution); s.setString(2,key); try (ResultSet r=s.executeQuery()) { if (!r.next() || !intent.equals(r.getString(1))) throw new FinanceException(FinanceError.IDEMPOTENCY_CONFLICT); }
        }
    }

    public void replayOutbox(Authentication authentication, UUID institution, UUID event, String reason) {
        authorization.requireOperator(authentication, institution, reason);
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement s = c.prepareStatement("update finance_outbox set status='PENDING',attempts=0,available_at=now() where event_id=? and institution_id=? and status='DLQ'")) {
                s.setObject(1,event); s.setObject(2,institution);
                if (s.executeUpdate() != 1) throw new FinanceException(FinanceError.NOT_FOUND);
                audit(c,null,institution,"OUTBOX_REPLAYED","SUCCESS",authentication.getName(),reason);
                c.commit();
            } catch (RuntimeException | SQLException failure) {
                rollback(c);
                if (failure instanceof FinanceException finance) throw finance;
                throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
            }
        } catch (SQLException failure) { throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE); }
    }

    public int deliverOutbox(AccountingProjection projection) {
        if (projection == null) throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE);
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                int delivered = 0;
                try (PreparedStatement s = c.prepareStatement("select event_id,institution_id,demand_id,action,correlation_id,traceparent,attempts from finance_outbox where status='PENDING' and available_at<=now() order by created_at limit 100 for update skip locked"); ResultSet r = s.executeQuery()) {
                    while (r.next()) {
                        UUID event = r.getObject(1, UUID.class);
                        int attempts = r.getInt(7) + 1;
                        boolean success;
                        try {
                            projection.accept(event, r.getObject(2, UUID.class), r.getObject(3, UUID.class),
                                    r.getString(4), r.getObject(5, UUID.class), r.getString(6));
                            success = true;
                        }
                        catch (RuntimeException unavailable) { success = false; }
                        try (PreparedStatement update = c.prepareStatement("update finance_outbox set status=?,attempts=?,available_at=now()+interval '30 seconds' where event_id=?")) {
                            update.setString(1, success ? "DELIVERED" : attempts >= 3 ? "DLQ" : "PENDING");
                            update.setInt(2,attempts); update.setObject(3,event); update.executeUpdate();
                        }
                        if (success) {
                            delivered++;
                            metrics.counter("finance.outbox.delivered").increment();
                            LOG.info(FinanceStructuredLog.accountingDelivery("DELIVERED", r.getObject(2, UUID.class),
                                    r.getObject(3, UUID.class), event, r.getObject(5, UUID.class), r.getString(6)));
                        }
                        else {
                            insertDeliveryAudit(c, r.getObject(2, UUID.class), r.getObject(3, UUID.class),
                                    r.getString(4), attempts >= 3 ? "DLQ" : "RETRY",
                                    r.getObject(5, UUID.class), r.getString(6));
                            metrics.counter(attempts >= 3 ? "finance.outbox.dlq" : "finance.outbox.retry").increment();
                            LOG.info(FinanceStructuredLog.accountingDelivery(attempts >= 3 ? "DLQ" : "RETRY",
                                    r.getObject(2, UUID.class), r.getObject(3, UUID.class), event,
                                    r.getObject(5, UUID.class), r.getString(6)));
                        }
                    }
                }
                c.commit(); return delivered;
            } catch (RuntimeException | SQLException failure) { rollback(c); throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE); }
        } catch (SQLException failure) { throw new FinanceException(FinanceError.STORAGE_UNAVAILABLE); }
    }

    @FunctionalInterface
    public interface AccountingProjection {
        // Receivers deduplicate this durable event ID because recovery may redeliver after a crash.
        void accept(UUID eventId, UUID institutionId, UUID demandId, String action,
                    UUID correlationId, String traceparent);
    }

    private static void insertDeliveryAudit(Connection connection, UUID institutionId, UUID demandId,
                                            String action, String outcome, UUID correlationId,
                                            String traceparent) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "insert into finance_audit(audit_id,institution_id,demand_id,action,outcome,actor_id,reason,"
                        + "correlation_id,traceparent,created_at) values (?,?,?,?,?,?,?,?,?,now())")) {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, institutionId);
            statement.setObject(3, demandId);
            statement.setString(4, "ACCOUNTING_DELIVERY_" + action);
            statement.setString(5, outcome);
            statement.setString(6, "finance-outbox-worker");
            statement.setString(7, "accounting projection unavailable");
            statement.setObject(8, correlationId);
            statement.setString(9, traceparent);
            statement.executeUpdate();
        }
    }

    private static void rollback(Connection c) { try { c.rollback(); } catch (SQLException ignored) { } }

    private record DemandRow(BigDecimal outstanding, UUID studentId) { }
}
