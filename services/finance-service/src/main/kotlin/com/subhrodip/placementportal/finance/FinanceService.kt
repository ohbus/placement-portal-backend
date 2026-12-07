package com.subhrodip.placementportal.finance

import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.Logger
import org.slf4j.LoggerFactory

import javax.sql.DataSource
import java.math.BigDecimal
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.sql.Connection
import java.sql.Date
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Timestamp
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.UUID
import java.util.Arrays
import java.util.HexFormat

@Singleton
class FinanceService internal constructor(private val dataSource: DataSource, private val authorization: FinanceAuthorization, private val metrics: MeterRegistry) {
    private val log = LoggerFactory.getLogger(FinanceService::class.java)

    fun createFeeStructure(authentication: Authentication?, key: String?,
                           command: FeeStructureCommand?): FeeStructureView {
        if (command == null || command.institutionId == null || command.academicTermId == null ||
            command.name.isNullOrBlank() || command.name.length > 128 ||
            (command.reason?.length ?: 0) > 1024 ||
            (command.amount == null || !validMoney(command.amount)) || key == null || key.length !in 8..128) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
        authorization.requireOperator(authentication, command.institutionId, command.reason)
        val intent = intent(command.academicTermId, command.name, command.amount)
        return inIdempotentTransaction(
            onUniqueViolation = { connection ->
                val prior = findFeeStructureByKey(connection, command.institutionId, key)
                    ?: throw FinanceException(FinanceError.STORAGE_UNAVAILABLE)
                ensureIntent(connection, "fee_structures", command.institutionId, key, intent)
                prior.copy(duplicate = true)
            },
        ) { connection ->
            val prior = findFeeStructureByKey(connection, command.institutionId, key)
            if (prior != null) {
                ensureIntent(connection, "fee_structures", command.institutionId, key, intent)
                return@inIdempotentTransaction prior.copy(duplicate = true)
            }
            val id = UUID.randomUUID()
            connection.prepareStatement(
                "insert into fee_structures(fee_structure_id,institution_id,academic_term_id,name,amount," +
                    "idempotency_key,intent_hash,created_at) values (?,?,?,?,?,?,?,now())",
            ).use { statement ->
                statement.setObject(1, id)
                statement.setObject(2, command.institutionId)
                statement.setObject(3, command.academicTermId)
                statement.setString(4, command.name)
                statement.setBigDecimal(5, command.amount)
                statement.setString(6, key)
                statement.setString(7, intent)
                statement.executeUpdate()
            }
            audit(connection, null, command.institutionId, "FEE_STRUCTURE_CREATED", "SUCCESS", authentication!!.name, command.reason)
            FeeStructureView(id, command.institutionId, command.academicTermId, command.name, command.amount, false)
        }
    }

    fun createInstalment(authentication: Authentication?, key: String?, command: InstalmentCommand?): InstalmentView {
        if (command == null || command.institutionId == null || command.demandId == null ||
            (command.reason?.length ?: 0) > 1024 ||
            (command.amount == null || !validMoney(command.amount)) || command.dueDate == null ||
            command.dueDate.isBlank() || key == null || key.length !in 8..128) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
        try {
            LocalDate.parse(command.dueDate)
        } catch (_: DateTimeParseException) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
        authorization.requireOperator(authentication, command.institutionId, command.reason)
        val intent = intent(command.demandId, command.amount, command.dueDate)
        return inIdempotentTransaction(
            onUniqueViolation = { connection ->
                val prior = findInstalmentByKey(connection, command.institutionId, key)
                    ?: throw FinanceException(FinanceError.STORAGE_UNAVAILABLE)
                ensureIntent(connection, "instalments", command.institutionId, key, intent)
                prior.copy(duplicate = true)
            },
        ) { connection ->
            val demand = demand(connection, command.institutionId, command.demandId)
                ?: throw FinanceException(FinanceError.INVALID_REQUEST)
            val prior = findInstalmentByKey(connection, command.institutionId, key)
            if (prior != null) {
                ensureIntent(connection, "instalments", command.institutionId, key, intent)
                return@inIdempotentTransaction prior.copy(duplicate = true)
            }
            val scheduled = scheduledInstalments(connection, command.institutionId, command.demandId)
            if (command.amount.compareTo(demand.outstanding.subtract(scheduled)) > 0) {
                throw FinanceException(FinanceError.INVALID_REQUEST)
            }
            val id = UUID.randomUUID()
            connection.prepareStatement(
                "insert into instalments(instalment_id,institution_id,demand_id,amount,due_date,status," +
                    "idempotency_key,intent_hash,created_at) values (?,?,?,?,?,?,?,?,now())",
            ).use { statement ->
                statement.setObject(1, id)
                statement.setObject(2, command.institutionId)
                statement.setObject(3, command.demandId)
                statement.setBigDecimal(4, command.amount)
                statement.setObject(5, Date.valueOf(command.dueDate))
                statement.setString(6, "DUE")
                statement.setString(7, key)
                statement.setString(8, intent)
                statement.executeUpdate()
            }
            audit(connection, command.demandId, command.institutionId, "INSTALMENT_CREATED", "SUCCESS", authentication!!.name, command.reason)
            InstalmentView(id, command.institutionId, command.demandId, command.amount, command.dueDate, "DUE", false)
        }
    }

    fun createDemand(authentication: Authentication?, key: String?, command: DemandCommand?): DemandView {
        if (command == null || command.institutionId == null || command.studentId == null ||
            command.academicTermId == null || (command.amount == null || !validMoney(command.amount)) ||
            command.dueDate.isNullOrBlank() || (command.reason?.length ?: 0) > 1024 ||
            key == null || key.length !in 8..128) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
        try {
            LocalDate.parse(command.dueDate)
        } catch (_: DateTimeParseException) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
        authorization.requireOperator(authentication, command.institutionId, command.reason)
        val concession = command.concession ?: BigDecimal.ZERO
        if (concession.stripTrailingZeros().scale() > 2 || concession.precision() > 18 || concession.signum() < 0 || concession.compareTo(command.amount) > 0) {
            throw FinanceException(FinanceError.CONCESSION_INVALID)
        }
        val outstanding = command.amount.subtract(concession)
        val intent = intent(command.amount, concession, command.studentId, command.academicTermId, command.dueDate)
        return inIdempotentTransaction(
            onUniqueViolation = { connection ->
                val prior = findDemandByKey(connection, command.institutionId, key)
                    ?: throw FinanceException(FinanceError.STORAGE_UNAVAILABLE)
                ensureIntent(connection, "demands", command.institutionId, key, intent)
                prior.copy(duplicate = true)
            },
        ) { connection ->
            val prior = findDemandByKey(connection, command.institutionId, key)
            if (prior != null) {
                ensureIntent(connection, "demands", command.institutionId, key, intent)
                return@inIdempotentTransaction prior.copy(duplicate = true)
            }
            val feeStructureId = validateAssessment(connection, command)
            val demandId = UUID.randomUUID()
            insertDemand(connection, demandId, feeStructureId, command, concession, outstanding, key, intent)
            audit(connection, demandId, command.institutionId, "DEMAND_CREATED", "SUCCESS", authentication!!.name, command.reason)
            DemandView(
                demandId,
                command.institutionId,
                command.studentId,
                command.academicTermId,
                command.amount,
                concession,
                outstanding,
                command.dueDate,
                "OUTSTANDING",
                false,
            )
        }
    }

    fun setEligibility(authentication: Authentication?, key: String?, command: EligibilityCommand?): Map<String, Any> {
        if (command == null || command.institutionId == null || command.academicTermId == null ||
            command.studentId == null || command.reason.isNullOrBlank() ||
            command.reason.length > 1024 || key == null || key.length !in 8..128 ||
            command.validUntil.isNullOrBlank()) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
        val validUntil = try {
            LocalDate.parse(command.validUntil)
        } catch (_: DateTimeParseException) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
        val today = LocalDate.now(ZoneOffset.UTC)
        if (!validUntil.isAfter(today) || validUntil.isAfter(today.plusYears(1))) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
        authorization.requireOperator(authentication, command.institutionId, command.reason)
        val intent = intent(command.academicTermId, command.studentId, command.eligible, validUntil)
        return inIdempotentTransaction(
            onUniqueViolation = { connection ->
                ensureIntent(connection, "finance_eligibility_commands", command.institutionId, key, intent)
                mapOf("status" to "DUPLICATE", "studentId" to command.studentId)
            },
        ) { connection ->
            connection.prepareStatement(
                "select intent_hash from finance_eligibility_commands where institution_id=? and idempotency_key=?",
            ).use { prior ->
                prior.setObject(1, command.institutionId)
                prior.setString(2, key)
                prior.executeQuery().use { result ->
                    if (result.next()) {
                        if (intent != result.getString(1)) throw FinanceException(FinanceError.IDEMPOTENCY_CONFLICT)
                        return@inIdempotentTransaction mapOf("status" to "DUPLICATE", "studentId" to command.studentId)
                    }
                }
            }
            connection.prepareStatement(
                "insert into finance_eligibility_commands(institution_id,idempotency_key,intent_hash) values (?,?,?)",
            ).use { insert ->
                insert.setObject(1, command.institutionId)
                insert.setString(2, key)
                insert.setString(3, intent)
                insert.executeUpdate()
            }
            connection.prepareStatement(
                "insert into finance_student_eligibility(institution_id,academic_term_id,student_id,eligible,valid_until) values (?,?,?,?,?) " +
                    "on conflict (institution_id,academic_term_id,student_id) do update set eligible=excluded.eligible,valid_until=excluded.valid_until",
            ).use { update ->
                update.setObject(1, command.institutionId)
                update.setObject(2, command.academicTermId)
                update.setObject(3, command.studentId)
                update.setBoolean(4, command.eligible)
                update.setTimestamp(5, Timestamp.from(validUntil.atStartOfDay(ZoneOffset.UTC).toInstant()))
                update.executeUpdate()
            }
            audit(
                connection,
                null,
                command.institutionId,
                "STUDENT_ELIGIBILITY_SET",
                "SUCCESS",
                authentication!!.name,
                command.reason,
            )
            mapOf("status" to "APPLIED", "studentId" to command.studentId, "eligible" to command.eligible)
        }
    }

    fun pay(authentication: Authentication?, key: String?, command: PaymentCommand?): PaymentView {
        return pay(authentication, key, command, null, null)
    }

    fun pay(authentication: Authentication?, key: String?, command: PaymentCommand?,
                            correlationId: UUID?, traceparent: String?): PaymentView {
        if (command == null || command.institutionId == null || command.demandId == null ||
                (command.amount == null || !validMoney(command.amount)) ||
                command.providerReference.isNullOrBlank() || command.providerReference.length > 256 ||
                command.reason.isNullOrBlank() || command.reason.length > 1024 ||
                key == null || key.length !in 8..128) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
        validateTraceContext(correlationId, traceparent)
        authorization.requireInstitution(authentication, command.institutionId)
        if (!validOutcome(command.outcome)) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
        return payment(authentication, key, command.institutionId, command.demandId, command.amount,
                command.providerReference, command.outcome, command.reason, false, false,
                correlationId, traceparent)
    }

    fun callback(authentication: Authentication?, key: String?, command: CallbackCommand?): PaymentView {
        return callback(authentication, key, command, null, null)
    }

    fun callback(authentication: Authentication?, key: String?, command: CallbackCommand?,
                                correlationId: UUID?, traceparent: String?): PaymentView {
        if (command == null || command.institutionId == null || command.demandId == null ||
                (command.amount == null || !validMoney(command.amount)) ||
                command.providerReference.isNullOrBlank() || command.providerReference.length > 256 ||
                command.reason.isNullOrBlank() || command.reason.length > 1024 ||
                key == null || key.length !in 8..128 || !validOutcome(command.outcome)) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
        validateTraceContext(correlationId, traceparent)
        authorization.requireCallback(authentication, command.institutionId)
        return payment(authentication, key, command.institutionId, command.demandId, command.amount,
                command.providerReference, command.outcome, command.reason, true, false, correlationId, traceparent)
    }

    fun recordManualReceipt(authentication: Authentication?, key: String?, command: ReceiptCommand?): PaymentView {
        return recordManualReceipt(authentication, key, command, null, null)
    }

    fun recordManualReceipt(authentication: Authentication?, key: String?, command: ReceiptCommand?,
                                           correlationId: UUID?, traceparent: String?): PaymentView {
        if (command == null || command.institutionId == null || command.demandId == null ||
                (command.amount == null || !validMoney(command.amount)) || command.reason.isNullOrBlank() ||
                command.reason.length > 1024 || key == null || key.length !in 8..128) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
        validateTraceContext(correlationId, traceparent)
        authorization.requireOperator(authentication, command.institutionId, command.reason)
        return payment(authentication, key, command.institutionId, command.demandId, command.amount,
                "manual:" + key, "RECONCILED", command.reason, false, true, correlationId, traceparent)
    }

    private fun payment(
        authentication: Authentication?,
        key: String?,
        institutionId: UUID,
        demandId: UUID,
        amount: BigDecimal,
        providerReference: String,
        outcome: String?,
        reason: String?,
        callback: Boolean,
        operatorPayment: Boolean,
        correlationId: UUID?,
        traceparent: String?,
    ): PaymentView {
        val intent = intent(amount, providerReference, demandId, outcome)
        var metricStatus: String? = null
        val view = inIdempotentTransaction(
            onUniqueViolation = { connection ->
                val prior = findRequestByKey(connection, institutionId, key, callback)
                if (prior != null) {
                    ensureRequestIntent(connection, institutionId, key, intent, callback)
                    return@inIdempotentTransaction prior.copy(duplicate = true)
                }
                val byProvider = findPaymentByProvider(connection, institutionId, providerReference)
                if (byProvider != null && (byProvider.amount.compareTo(amount) != 0 || byProvider.demandId != demandId)) {
                    throw FinanceException(FinanceError.QUARANTINED)
                }
                throw FinanceException(FinanceError.CALLBACK_CONFLICT)
            },
        ) { connection ->
            val demand = demand(connection, institutionId, demandId)
                ?: throw FinanceException(FinanceError.NOT_FOUND)
            if (!callback && !operatorPayment) {
                authorization.requirePaymentActor(authentication, institutionId, demand.studentId, reason)
            }
            val prior = findRequestByKey(connection, institutionId, key, callback)
            if (prior != null) {
                ensureRequestIntent(connection, institutionId, key, intent, callback)
                return@inIdempotentTransaction prior.copy(duplicate = true)
            }
            val byProvider = findPaymentByProvider(connection, institutionId, providerReference)
            if (byProvider != null) {
                val desiredStatus = paymentStatus(outcome)
                if (byProvider.amount.compareTo(amount) != 0 || byProvider.demandId != demandId) {
                    quarantine(connection, institutionId, demandId, providerReference, amount)
                    audit(connection, demandId, institutionId, "CALLBACK_QUARANTINED", "CONFLICT", authentication!!.name, reason, correlationId, traceparent)
                    throwAfterCommit(connection, FinanceError.QUARANTINED)
                }
                if ("RECONCILED" == desiredStatus && "SUCCEEDED" == byProvider.status) {
                    updatePaymentStatus(connection, byProvider.paymentId, desiredStatus)
                    audit(connection, demandId, institutionId, "PAYMENT_RECONCILED", "SUCCESS", authentication!!.name, reason, correlationId, traceparent)
                    recordRequest(connection, institutionId, key, intent, byProvider.paymentId, callback)
                    return@inIdempotentTransaction PaymentView(
                        byProvider.paymentId, demandId, institutionId, amount, providerReference, desiredStatus, false,
                    )
                }
                if (byProvider.status == desiredStatus ||
                    ("RECONCILED" == byProvider.status && "SUCCEEDED" == desiredStatus)) {
                    recordRequest(connection, institutionId, key, intent, byProvider.paymentId, callback)
                    return@inIdempotentTransaction PaymentView(
                        byProvider.paymentId, byProvider.demandId, byProvider.institutionId,
                        byProvider.amount, byProvider.providerReference, byProvider.status, true,
                    )
                }
                if ("PENDING" == byProvider.status &&
                    ("RECONCILED" == desiredStatus || "SUCCEEDED" == desiredStatus || "FAILED" == desiredStatus)) {
                    if (isCollected(desiredStatus) && amount.compareTo(demand.outstanding) > 0) {
                        throw FinanceException(FinanceError.INVALID_REQUEST)
                    }
                    updatePaymentStatus(connection, byProvider.paymentId, desiredStatus)
                    if (isCollected(desiredStatus)) {
                        val remaining = demand.outstanding.subtract(amount)
                        updateDemand(connection, demandId, remaining, if (remaining.signum() == 0) "PAID" else "OUTSTANDING")
                        insertReceipt(connection, byProvider.paymentId, institutionId, demandId, amount)
                    }
                    audit(connection, demandId, institutionId, "PAYMENT_$desiredStatus", "SUCCESS", authentication!!.name, reason, correlationId, traceparent)
                    recordRequest(connection, institutionId, key, intent, byProvider.paymentId, callback)
                    metricStatus = desiredStatus
                    return@inIdempotentTransaction PaymentView(
                        byProvider.paymentId, demandId, institutionId, amount, providerReference, desiredStatus, false,
                    )
                }
                quarantine(connection, institutionId, demandId, providerReference, amount)
                audit(connection, demandId, institutionId, "CALLBACK_QUARANTINED", "CONFLICT", authentication!!.name, reason, correlationId, traceparent)
                throwAfterCommit(connection, FinanceError.QUARANTINED)
            }
            val paymentId = UUID.randomUUID()
            val status = paymentStatus(outcome)
            insertPayment(
                connection,
                paymentId,
                institutionId,
                demandId,
                amount,
                providerReference,
                status,
                if (callback) intent("callback", key) else key,
                intent,
            )
            if (isCollected(status)) {
                if (amount.compareTo(demand.outstanding) > 0) {
                    throw FinanceException(FinanceError.INVALID_REQUEST)
                }
                val remaining = demand.outstanding.subtract(amount)
                updateDemand(connection, demandId, remaining, if (remaining.signum() == 0) "PAID" else "OUTSTANDING")
                insertReceipt(connection, paymentId, institutionId, demandId, amount)
            }
            audit(connection, demandId, institutionId, "PAYMENT_$status", "SUCCESS", authentication!!.name, reason, correlationId, traceparent)
            recordRequest(connection, institutionId, key, intent, paymentId, callback)
            metricStatus = status
            PaymentView(paymentId, demandId, institutionId, amount, providerReference, status, false)
        }
        metricStatus?.let { metrics.counter("finance.payments", "status", it).increment() }
        logPayment(view, correlationId, traceparent)
        return view
    }

    private fun throwAfterCommit(connection: Connection, error: FinanceError): Nothing {
        connection.commit()
        throw FinanceException(error)
    }

    private fun logPayment(payment: PaymentView, correlationId: UUID?, traceparent: String?) {
        log.info(FinanceStructuredLog.payment(payment.status, payment.institutionId, payment.demandId,
                payment.paymentId, correlationId, traceparent))
    }





    private fun validMoney(value: BigDecimal?): Boolean {
        return value != null && value.signum() > 0 && value.stripTrailingZeros().scale() <= 2 &&
                value.precision() - value.scale() <= 16
    }

    private fun intent(vararg values: Any?): String {
        val normalized = Array<Any?>(values.size) { index ->
            val value = values[index]
            if (value is BigDecimal) value.stripTrailingZeros().toPlainString() else value
        }
        try {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(Arrays.deepToString(normalized).toByteArray(StandardCharsets.UTF_8))
            return HexFormat.of().formatHex(digest)
        } catch (_: NoSuchAlgorithmException) {
            throw FinanceException(FinanceError.STORAGE_UNAVAILABLE)
        }
    }

    private fun validOutcome(outcome: String?): Boolean {
        return "PENDING".equals(outcome) || "SUCCESS".equals(outcome) || "FAIL".equals(outcome) ||
                "RECONCILED".equals(outcome)
    }

    private fun paymentStatus(outcome: String?): String {
        return when (outcome) {
                "PENDING" -> "PENDING"
                "RECONCILED" -> "RECONCILED"
                "SUCCESS" -> "SUCCEEDED"
            else -> "FAILED"
        }
    }

    private fun isCollected(status: String): Boolean {
        return "SUCCEEDED".equals(status) || "RECONCILED".equals(status)
    }

    private fun insertDemand(
        c: Connection,
        id: UUID,
        feeStructureId: UUID,
        command: DemandCommand,
        concession: BigDecimal,
        outstanding: BigDecimal,
        key: String?,
        intent: String,
    ) {
        c.prepareStatement(
            "insert into demands(demand_id,fee_structure_id,institution_id,student_id,academic_term_id,amount,concession,outstanding,due_date,status,idempotency_key,intent_hash,created_at,updated_at) values (?,?,?,?,?,?,?,?,?,?,?,?,now(),now())",
        ).use { s ->
            s.setObject(1, id)
            s.setObject(2, feeStructureId)
            s.setObject(3, command.institutionId)
            s.setObject(4, command.studentId)
            s.setObject(5, command.academicTermId)
            s.setBigDecimal(6, command.amount)
            s.setBigDecimal(7, concession)
            s.setBigDecimal(8, outstanding)
            s.setObject(9, Date.valueOf(command.dueDate))
            s.setString(10, "OUTSTANDING")
            s.setObject(11, key)
            s.setString(12, intent)
            s.executeUpdate()
        }
    }

    private fun insertPayment(c: Connection, id: UUID, institution: UUID, demand: UUID, amount: BigDecimal,
                                      reference: String, status: String, key: String?, intent: String) {
        c.prepareStatement("insert into payments(payment_id,institution_id,demand_id,amount,provider_reference,status,idempotency_key,intent_hash,created_at,updated_at) values (?,?,?,?,?,?,?,?,now(),now())").use { s ->
s.setObject(1,id)
s.setObject(2,institution)
s.setObject(3,demand)
s.setBigDecimal(4,amount)
            s.setString(5,reference)
s.setString(6,status)
s.setString(7,key)
s.setString(8,intent)
s.executeUpdate()
}
    }

    private fun insertReceipt(c: Connection, payment: UUID, institution: UUID, demand: UUID, amount: BigDecimal) {
        c.prepareStatement("insert into receipts(receipt_id,payment_id,institution_id,demand_id,amount,created_at) values (?,?,?,?,?,now())").use { s ->
s.setObject(1,UUID.randomUUID())
s.setObject(2,payment)
s.setObject(3,institution)
s.setObject(4,demand)
s.setBigDecimal(5,amount)
s.executeUpdate()
}
    }

    private fun updateDemand(c: Connection, id: UUID, remaining: BigDecimal, status: String) {
        c.prepareStatement("update demands set outstanding=?,status=?,updated_at=now() where demand_id=?").use { s ->
s.setBigDecimal(1,remaining)
s.setString(2,status)
s.setObject(3,id)
s.executeUpdate()
}
    }

    private fun updatePaymentStatus(c: Connection, id: UUID, status: String) {
        c.prepareStatement("update payments set status=?,updated_at=now() where payment_id=?").use { s ->
s.setString(1, status)
s.setObject(2, id)
s.executeUpdate()
}
    }

    private fun quarantine(c: Connection, institution: UUID, demand: UUID, reference: String, amount: BigDecimal) {
        c.prepareStatement("insert into payment_quarantine(quarantine_id,institution_id,demand_id,provider_reference,amount,created_at) values (?,?,?,?,?,now()) on conflict (institution_id,demand_id,provider_reference,amount) do nothing").use { s ->
s.setObject(1,UUID.randomUUID())
s.setObject(2,institution)
s.setObject(3,demand)
s.setString(4,reference)
s.setBigDecimal(5,amount)
s.executeUpdate()
}
    }

    private fun audit(c: Connection, demand: UUID?, institution: UUID, action: String, outcome: String?, actor: String, reason: String?) {
        audit(c, demand, institution, action, outcome, actor, reason, null, null)
    }

    private fun audit(c: Connection, demand: UUID?, institution: UUID, action: String, outcome: String?, actor: String,
                              reason: String?, correlationId: UUID?, traceparent: String?) {
        c.prepareStatement("insert into finance_audit(audit_id,institution_id,demand_id,action,outcome,actor_id,reason,correlation_id,traceparent,created_at) values (?,?,?,?,?,?,?,?,?,now())").use { s ->
s.setObject(1,UUID.randomUUID())
s.setObject(2,institution)
s.setObject(3,demand)
s.setString(4,action)
s.setString(5,outcome)
s.setString(6,actor)
s.setString(7,reason)
            s.setObject(8, correlationId)
s.setString(9, traceparent)
s.executeUpdate()
}
        c.prepareStatement("insert into finance_outbox(event_id,institution_id,demand_id,action,correlation_id,traceparent) values (?,?,?,?,?,?)").use { s ->
s.setObject(1,UUID.randomUUID())
s.setObject(2,institution)
s.setObject(3,demand)
s.setString(4,action)
            s.setObject(5, correlationId)
s.setString(6, traceparent)
s.executeUpdate()
}
    }

    private fun validateTraceContext(correlationId: UUID?, traceparent: String?) {
        if (correlationId == null && (traceparent == null || traceparent.isBlank())) return
        if (correlationId == null || traceparent == null || !traceparent.matches(TRACEPARENT_PATTERN)) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
    }

    private fun findFeeStructureByKey(c: Connection, institution: UUID, key: String?): FeeStructureView? {
        c.prepareStatement("select fee_structure_id,institution_id,academic_term_id,name,amount " +
                "from fee_structures where institution_id=? and idempotency_key=?").use { s ->
s.setObject(1, institution)
s.setString(2, key)
            s.executeQuery().use { r ->
return if (r.next()) FeeStructureView(r.getObject(1, UUID::class.java), r.getObject(2, UUID::class.java),
                        r.getObject(3, UUID::class.java), r.getString(4), r.getBigDecimal(5), false) else null
}
}
    }

    private fun findInstalmentByKey(c: Connection, institution: UUID, key: String?): InstalmentView? {
        c.prepareStatement("select instalment_id,institution_id,demand_id,amount,due_date,status " +
                "from instalments where institution_id=? and idempotency_key=?").use { s ->
s.setObject(1, institution)
s.setString(2, key)
            s.executeQuery().use { r ->
return if (r.next()) InstalmentView(r.getObject(1, UUID::class.java), r.getObject(2, UUID::class.java),
                        r.getObject(3, UUID::class.java), r.getBigDecimal(4), r.getDate(5).toString(), r.getString(6), false) else null
}
}
    }

    private fun scheduledInstalments(c: Connection, institution: UUID, demand: UUID): BigDecimal {
        c.prepareStatement(
                "select coalesce(sum(amount),0) from instalments where institution_id=? and demand_id=?").use { s ->
s.setObject(1, institution)
s.setObject(2, demand)
            s.executeQuery().use { r ->
if (!r.next()) {
                    throw SQLException("missing instalment aggregate")
                }
                return r.getBigDecimal(1)
}
}
    }

    private fun ensureIntent(c: Connection, table: String, institution: UUID, key: String?, intent: String) {
        c.prepareStatement("select intent_hash from $table where institution_id=? and idempotency_key=?").use { s ->
            s.setObject(1, institution)
            s.setString(2, key)
            s.executeQuery().use { r ->
                if (r.next() && intent != r.getString(1)) {
                    throw FinanceException(FinanceError.IDEMPOTENCY_CONFLICT)
                }
            }
        }
    }

    private fun findDemandByKey(c: Connection, institution: UUID, key: String?): DemandView? {
        c.prepareStatement("select demand_id,institution_id,student_id,academic_term_id,amount,concession,outstanding,due_date,status from demands where institution_id=? and idempotency_key=?").use { s ->
s.setObject(1,institution)
s.setString(2,key)
s.executeQuery().use { r ->
return if (r.next()) readDemand(r,false) else null
}
}
    }

    private fun demand(c: Connection, institution: UUID, id: UUID): DemandRow? {
        c.prepareStatement("select outstanding,student_id from demands where institution_id=? and demand_id=? for update").use { s ->
s.setObject(1,institution)
s.setObject(2,id)
s.executeQuery().use { r ->
return if (r.next()) DemandRow(r.getBigDecimal(1), r.getObject(2, UUID::class.java)) else null
}
}
    }

    private fun findPaymentByProvider(c: Connection, institution: UUID, reference: String): PaymentView? {
        c.prepareStatement("select payment_id,demand_id,institution_id,amount,provider_reference,status from payments where institution_id=? and provider_reference=?").use { s ->
s.setObject(1,institution)
s.setString(2,reference)
s.executeQuery().use { r ->
return if (r.next()) readPayment(r,true) else null
}
}
    }

    private fun readDemand(r: ResultSet, duplicate: Boolean): DemandView {
        return DemandView(r.getObject(1,UUID::class.java),r.getObject(2,UUID::class.java),r.getObject(3,UUID::class.java),r.getObject(4,UUID::class.java),r.getBigDecimal(5),r.getBigDecimal(6),r.getBigDecimal(7),r.getDate(8).toString(),r.getString(9),duplicate)
    }

    private fun readPayment(r: ResultSet, duplicate: Boolean): PaymentView {
        return PaymentView(r.getObject(1,UUID::class.java),r.getObject(2,UUID::class.java),r.getObject(3,UUID::class.java),r.getBigDecimal(4),r.getString(5),r.getString(6),duplicate)
    }

    private fun validateAssessment(c: Connection, command: DemandCommand): UUID {
        c.prepareStatement("select f.fee_structure_id,f.amount from fee_structures f join finance_student_eligibility e on e.institution_id=f.institution_id and e.academic_term_id=f.academic_term_id where f.institution_id=? and f.academic_term_id=? and f.active=true and e.student_id=? and e.eligible=true and e.valid_until>now()").use { s ->
s.setObject(1, command.institutionId)
s.setObject(2, command.academicTermId)
s.setObject(3, command.studentId)
            s.executeQuery().use { r ->
if (!r.next() || r.getBigDecimal(2).compareTo(command.amount) != 0) throw FinanceException(FinanceError.INVALID_REQUEST)
                val id = r.getObject(1, UUID::class.java)
                if (r.next()) throw FinanceException(FinanceError.INVALID_REQUEST)
                return id
}
}
    }

    private fun recordRequest(c: Connection, institution: UUID, key: String?, intent: String, payment: UUID, callback: Boolean) {
        c.prepareStatement("insert into " + (if (callback) "finance_callbacks" else "finance_command_keys") + "(institution_id,idempotency_key,intent_hash,payment_id) values (?,?,?,?)").use { s ->
s.setObject(1,institution)
s.setString(2,key)
s.setString(3,intent)
s.setObject(4,payment)
s.executeUpdate()
}
    }

    private fun findRequestByKey(c: Connection, institution: UUID, key: String?, callback: Boolean): PaymentView? {
        c.prepareStatement("select p.payment_id,p.demand_id,p.institution_id,p.amount,p.provider_reference,p.status from " + (if (callback) "finance_callbacks" else "finance_command_keys") + " c join payments p on p.payment_id=c.payment_id where c.institution_id=? and c.idempotency_key=?").use { s ->
s.setObject(1,institution)
s.setString(2,key)
s.executeQuery().use { r ->
return if (r.next()) readPayment(r,true) else null
}
}
    }

    private fun ensureRequestIntent(c: Connection, institution: UUID, key: String?, intent: String, callback: Boolean) {
        c.prepareStatement("select intent_hash from " + (if (callback) "finance_callbacks" else "finance_command_keys") + " where institution_id=? and idempotency_key=?").use { s ->
s.setObject(1,institution)
s.setString(2,key)
s.executeQuery().use { r ->
if (!r.next() || !intent.equals(r.getString(1))) throw FinanceException(FinanceError.IDEMPOTENCY_CONFLICT)
}
}
    }

    fun replayOutbox(authentication: Authentication?, institution: UUID, event: UUID, reason: String?) {
        if ((reason?.length ?: 0) > 1024) {
            throw FinanceException(FinanceError.INVALID_REQUEST)
        }
        authorization.requireOperator(authentication, institution, reason)
        inTransaction { c ->
            c.prepareStatement(
                "update finance_outbox set status='PENDING',attempts=0,available_at=now() where event_id=? and institution_id=? and status='DLQ'",
            ).use { s ->
                s.setObject(1, event)
                s.setObject(2, institution)
                if (s.executeUpdate() != 1) throw FinanceException(FinanceError.NOT_FOUND)
                audit(c, null, institution, "OUTBOX_REPLAYED", "SUCCESS", authentication!!.name, reason)
            }
        }
    }

    fun deliverOutbox(projection: AccountingProjection?): Int {
        if (projection == null) throw FinanceException(FinanceError.STORAGE_UNAVAILABLE)
        return inTransaction { c ->
            var delivered = 0
            c.prepareStatement(
                "select event_id,institution_id,demand_id,action,correlation_id,traceparent,attempts from finance_outbox where status='PENDING' and available_at<=now() order by created_at limit 100 for update skip locked",
            ).use { s ->
                s.executeQuery().use { r ->
                    while (r.next()) {
                        val event = r.getObject(1, UUID::class.java)
                        val institutionId = r.getObject(2, UUID::class.java)
                        val demandId = r.getObject(3, UUID::class.java)
                        val action = r.getString(4)
                        val correlationId = r.getObject(5, UUID::class.java)
                        val traceparent = r.getString(6)
                        val attempts = r.getInt(7) + 1
                        val savepoint = c.setSavepoint()
                        val success = try {
                            projection.accept(c, event, institutionId, demandId, action, correlationId, traceparent)
                            c.releaseSavepoint(savepoint)
                            true
                        } catch (_: RuntimeException) {
                            c.rollback(savepoint)
                            false
                        }
                        c.prepareStatement("update finance_outbox set status=?,attempts=?,available_at=now()+interval '30 seconds' where event_id=?").use { update ->
                            update.setString(1, if (success) "DELIVERED" else if (attempts >= 3) "DLQ" else "PENDING")
                            update.setInt(2, attempts)
                            update.setObject(3, event)
                            update.executeUpdate()
                        }
                        if (success) {
                            delivered++
                            metrics.counter("finance.outbox.delivered").increment()
                            log.info(FinanceStructuredLog.accountingDelivery("DELIVERED", institutionId, demandId, event, correlationId, traceparent))
                        } else {
                            insertDeliveryAudit(c, institutionId, demandId, action, if (attempts >= 3) "DLQ" else "RETRY", correlationId, traceparent)
                            metrics.counter(if (attempts >= 3) "finance.outbox.dlq" else "finance.outbox.retry").increment()
                            log.info(
                                FinanceStructuredLog.accountingDelivery(
                                    if (attempts >= 3) "DLQ" else "RETRY",
                                    institutionId,
                                    demandId,
                                    event,
                                    correlationId,
                                    traceparent,
                                ),
                            )
                        }
                    }
                }
            }
            delivered
        }
    }

    fun interface AccountingProjection {
        // Receivers deduplicate this durable event ID because recovery may redeliver after a crash.
        fun accept(
            connection: Connection,
            eventId: UUID,
            institutionId: UUID,
            demandId: UUID?,
            action: String,
            correlationId: UUID?,
            traceparent: String?,
        )
    }

    private fun <T> inTransaction(block: (Connection) -> T): T {
        try {
            dataSource.connection.use { connection ->
                connection.autoCommit = false
                try {
                    val result = block(connection)
                    connection.commit()
                    return result
                } catch (failure: RuntimeException) {
                    rollback(connection)
                    if (failure is FinanceException) throw failure
                    throw FinanceException(FinanceError.STORAGE_UNAVAILABLE)
                } catch (_: SQLException) {
                    rollback(connection)
                    throw FinanceException(FinanceError.STORAGE_UNAVAILABLE)
                }
            }
        } catch (failure: FinanceException) {
            throw failure
        } catch (_: SQLException) {
            throw FinanceException(FinanceError.STORAGE_UNAVAILABLE)
        }
    }

    private fun <T> inIdempotentTransaction(
        onUniqueViolation: (Connection) -> T,
        block: (Connection) -> T,
    ): T = inTransaction { connection ->
        try {
            block(connection)
        } catch (conflict: SQLException) {
            if (conflict.sqlState != "23505") throw conflict
            rollback(connection)
            onUniqueViolation(connection)
        }
    }

    private fun insertDeliveryAudit(connection: Connection, institutionId: UUID, demandId: UUID?,
                                            action: String, outcome: String?, correlationId: UUID?,
                                            traceparent: String?) {
        connection.prepareStatement(
                "insert into finance_audit(audit_id,institution_id,demand_id,action,outcome,actor_id,reason," +
                "correlation_id,traceparent,created_at) values (?,?,?,?,?,?,?,?,?,now())").use { statement ->
statement.setObject(1, UUID.randomUUID())
            statement.setObject(2, institutionId)
            statement.setObject(3, demandId)
            statement.setString(4, "ACCOUNTING_DELIVERY_" + action)
            statement.setString(5, outcome)
            statement.setString(6, "finance-outbox-worker")
            statement.setString(7, "accounting projection unavailable")
            statement.setObject(8, correlationId)
            statement.setString(9, traceparent)
            statement.executeUpdate()
}
    }

    private fun rollback(c: Connection) { try { c.rollback() } catch (ignored: SQLException) { } }

    private data class DemandRow(val outstanding: BigDecimal, val studentId: UUID)

    private companion object {
        val TRACEPARENT_PATTERN = Regex("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$")
    }
}
