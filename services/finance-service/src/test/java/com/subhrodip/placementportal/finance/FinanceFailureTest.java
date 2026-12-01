package com.subhrodip.placementportal.finance;

import io.micronaut.security.authentication.Authentication;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class FinanceFailureTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID DEMAND = UUID.fromString("00000000-0000-0000-0000-000000000201");
    private static final Authentication OPERATOR = Authentication.build("operator", List.of("finance.operator"),
            Map.of("iss", "https://issuer.test", "sub", "operator", "aud", "finance", "institution_id", INSTITUTION.toString(), "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", "authenticator-backed"));

    @Test
    void connectionFailuresFailClosed() {
        FinanceService service = new FinanceService(dataSource(true), new FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed"), new SimpleMeterRegistry());
        assertStorage(() -> service.createFeeStructure(OPERATOR, "fee-failure-1",
                new FeeStructureCommand(INSTITUTION, UUID.randomUUID(), "Tuition", new BigDecimal("10.00"), "setup")));
        assertStorage(() -> service.createInstalment(OPERATOR, "instalment-failure-1",
                new InstalmentCommand(INSTITUTION, DEMAND, new BigDecimal("10.00"), "2026-09-01", "setup")));
        assertStorage(() -> service.createDemand(OPERATOR, "demand-failure-1",
                new DemandCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("10.00"),
                        BigDecimal.ZERO, "2026-09-01", "setup")));
        assertStorage(() -> service.pay(OPERATOR, "payment-failure-1",
                new PaymentCommand(INSTITUTION, DEMAND, new BigDecimal("10.00"), "SUCCESS", "provider", "pay")));
    }

    @Test
    void statementFailuresFailClosedInsideTransactions() {
        FinanceService service = new FinanceService(dataSource(false), new FinanceAuthorization("https://issuer.test", "finance", "authenticator-backed"), new SimpleMeterRegistry());
        assertStorage(() -> service.createFeeStructure(OPERATOR, "fee-failure-2",
                new FeeStructureCommand(INSTITUTION, UUID.randomUUID(), "Tuition", new BigDecimal("10.00"), "setup")));
        assertStorage(() -> service.createInstalment(OPERATOR, "instalment-failure-2",
                new InstalmentCommand(INSTITUTION, DEMAND, new BigDecimal("10.00"), "2026-09-01", "setup")));
        assertStorage(() -> service.createDemand(OPERATOR, "demand-failure-2",
                new DemandCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("10.00"),
                        BigDecimal.ZERO, "2026-09-01", "setup")));
        assertStorage(() -> service.pay(OPERATOR, "payment-failure-2",
                new PaymentCommand(INSTITUTION, DEMAND, new BigDecimal("10.00"), "SUCCESS", "provider", "pay")));
    }

    private static void assertStorage(Runnable action) {
        FinanceException exception = assertThrows(FinanceException.class, action::run);
        assertEquals(FinanceError.STORAGE_UNAVAILABLE, exception.error());
    }

    private static DataSource dataSource(boolean failConnection) {
        return (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(), new Class<?>[]{DataSource.class},
                (proxy, method, args) -> {
                    if ("getConnection".equals(method.getName())) {
                        if (failConnection) {
                            throw new SQLException("synthetic database outage");
                        }
                        return connectionFailure();
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static Connection connectionFailure() {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if ("prepareStatement".equals(method.getName())) {
                        throw new SQLException("synthetic statement outage");
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class || type == short.class || type == byte.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0F;
        }
        if (type == double.class) {
            return 0.0D;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
