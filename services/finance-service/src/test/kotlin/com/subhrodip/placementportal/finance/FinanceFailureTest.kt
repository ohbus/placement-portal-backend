package com.subhrodip.placementportal.finance

import io.micronaut.security.authentication.Authentication
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Test

import javax.sql.DataSource
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.util.UUID

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows

class FinanceFailureTest {
    private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101")
    private val DEMAND = UUID.fromString("00000000-0000-0000-0000-000000000201")
    private val OPERATOR = Authentication.build("operator", listOf("finance.operator"),
            mapOf("iss" to "https://issuer.test", "sub" to "operator", "aud" to "finance", "institution_id" to INSTITUTION.toString(), "mfa_assurance" to "MFA_RECENT", "mfa_assurance_source" to "authenticator-backed"))

    @Test
    fun connectionFailuresFailClosed() {
        val service = FinanceService(dataSource(true), FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed"), SimpleMeterRegistry())
        assertStorage({ service.createFeeStructure(OPERATOR, "fee-failure-1",
                FeeStructureCommand(INSTITUTION, UUID.randomUUID(), "Tuition", BigDecimal("10.00"), "setup")) })
        assertStorage({ service.createInstalment(OPERATOR, "instalment-failure-1",
                InstalmentCommand(INSTITUTION, DEMAND, BigDecimal("10.00"), "2026-09-01", "setup")) })
        assertStorage({ service.createDemand(OPERATOR, "demand-failure-1",
                DemandCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), BigDecimal("10.00"),
                        BigDecimal.ZERO, "2026-09-01", "setup")) })
        assertStorage({ service.pay(OPERATOR, "payment-failure-1",
                PaymentCommand(INSTITUTION, DEMAND, BigDecimal("10.00"), "SUCCESS", "provider", "pay")) })
    }

    @Test
    fun statementFailuresFailClosedInsideTransactions() {
        val service = FinanceService(dataSource(false), FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed"), SimpleMeterRegistry())
        assertStorage({ service.createFeeStructure(OPERATOR, "fee-failure-2",
                FeeStructureCommand(INSTITUTION, UUID.randomUUID(), "Tuition", BigDecimal("10.00"), "setup")) })
        assertStorage({ service.createInstalment(OPERATOR, "instalment-failure-2",
                InstalmentCommand(INSTITUTION, DEMAND, BigDecimal("10.00"), "2026-09-01", "setup")) })
        assertStorage({ service.createDemand(OPERATOR, "demand-failure-2",
                DemandCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), BigDecimal("10.00"),
                        BigDecimal.ZERO, "2026-09-01", "setup")) })
        assertStorage({ service.pay(OPERATOR, "payment-failure-2",
                PaymentCommand(INSTITUTION, DEMAND, BigDecimal("10.00"), "SUCCESS", "provider", "pay")) })
    }

    @Test
    fun runtimeDriverFailuresInsideTransactionsFailClosed() {
        val runtimeFailureDataSource = Proxy.newProxyInstance(DataSource::class.java.classLoader, arrayOf(DataSource::class.java)) { _, method, _ ->
            if ("getConnection" == method.name) {
                Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, connMethod, _ ->
                    if ("prepareStatement" == connMethod.name) {
                        throw IllegalStateException("synthetic driver runtime failure")
                    }
                    defaultValue(connMethod.returnType)
                } as Connection
            } else {
                defaultValue(method.returnType)
            }
        } as DataSource
        val service = FinanceService(runtimeFailureDataSource, FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed"), SimpleMeterRegistry())
        assertStorage {
            service.createFeeStructure(OPERATOR, "fee-runtime-failure",
                FeeStructureCommand(INSTITUTION, UUID.randomUUID(), "Tuition", BigDecimal("10.00"), "setup"))
        }
    }

    @Test
    fun accountingDeliveryMapsSqlExceptionToStorageUnavailableAndRetries() {
        val eventId = UUID.randomUUID()
        val projectionFailureDataSource = Proxy.newProxyInstance(DataSource::class.java.classLoader, arrayOf(DataSource::class.java)) { _, method, _ ->
            if ("getConnection" == method.name) {
                var rowsRemaining = 1
                Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, connMethod, args ->
                    if ("prepareStatement" == connMethod.name) {
                        val sql = args?.getOrNull(0) as? String ?: ""
                        if (sql.contains("insert into finance_accounting_projection")) {
                            throw SQLException("synthetic projection table outage")
                        }
                        Proxy.newProxyInstance(PreparedStatement::class.java.classLoader, arrayOf(PreparedStatement::class.java)) { _, stmtMethod, _ ->
                            when (stmtMethod.name) {
                                "executeQuery" -> Proxy.newProxyInstance(ResultSet::class.java.classLoader, arrayOf(ResultSet::class.java)) { _, rsMethod, rsArgs ->
                                    when (rsMethod.name) {
                                        "next" -> (rowsRemaining-- > 0)
                                        "getObject" -> when (rsArgs?.getOrNull(0)) {
                                            1, 2, 3, 5 -> eventId
                                            else -> null
                                        }
                                        "getString" -> "PAYMENT_SUCCEEDED"
                                        "getInt" -> 0
                                        else -> defaultValue(rsMethod.returnType)
                                    }
                                } as ResultSet
                                "executeUpdate" -> 1
                                else -> defaultValue(stmtMethod.returnType)
                            }
                        } as PreparedStatement
                    } else {
                        defaultValue(connMethod.returnType)
                    }
                } as Connection
            } else {
                defaultValue(method.returnType)
            }
        } as DataSource
        val metrics = SimpleMeterRegistry()
        val service = FinanceService(projectionFailureDataSource, FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed"), metrics)
        FinanceAccountingDelivery(service).deliver()
        assertEquals(1.0, metrics.get("finance.outbox.retry").counter().count())
    }

    private fun assertStorage(action: Runnable) {
        val exception = assertThrows(FinanceException::class.java, { action.run() })
        assertEquals(FinanceError.STORAGE_UNAVAILABLE, exception.error())
    }

    private fun dataSource(failConnection: Boolean): DataSource {
        return (Proxy.newProxyInstance(DataSource::class.java.classLoader, arrayOf(DataSource::class.java),
                { proxy, method, args ->
                    if ("getConnection".equals(method.name)) {
                        if (failConnection) {
                            throw SQLException("synthetic database outage")
                        }
                        return@newProxyInstance connectionFailure()
                    }
                    defaultValue(method.returnType)
                 }) as DataSource)
    }

    private fun connectionFailure(): Connection {
        return (Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java),
                { proxy, method, args ->
                    if ("prepareStatement".equals(method.name)) {
                        throw SQLException("synthetic statement outage")
                    }
                    defaultValue(method.returnType)
                 }) as Connection)
    }

    private fun defaultValue(type: Class<*>): Any? {
        if (!type.isPrimitive) {
            return null
        }
        if (type == Boolean::class.java) {
            return false
        }
        if (type == Int::class.java || type == Short::class.java || type == Byte::class.java) {
            return 0
        }
        if (type == Long::class.java) {
            return 0L
        }
        if (type == Float::class.java) {
            return 0.0F
        }
        if (type == Double::class.java) {
            return 0.0
        }
        if (type == Char::class.java) {
            return '\u0000'
        }
        return null
    }
}
