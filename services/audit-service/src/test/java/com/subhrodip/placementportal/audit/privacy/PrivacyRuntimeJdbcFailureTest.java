package com.subhrodip.placementportal.audit.privacy;

import io.micronaut.http.HttpStatus;
import io.micronaut.security.authentication.Authentication;

import java.util.List;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import javax.sql.DataSource;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class PrivacyRuntimeJdbcFailureTest {
    private final PrivacyRuntimeService service = new PrivacyRuntimeService(null, Clock.systemUTC(), "keycloak");

    @Test
    void idempotencyInsertCollisionReturnsOnlyMatchingPersistedResponse() throws Throwable {
        UUID response = UUID.randomUUID();
        Connection connection = connection(new SQLException("duplicate", "23505"),
                Map.of("intent_hash", "hash", "response_id", response));
        assertEquals(response, invoke("claimIdempotency", connection, "operation", UUID.randomUUID(),
                "idempotency-key", "hash", UUID.randomUUID()));
        PrivacyRuntimeException conflict = assertThrows(PrivacyRuntimeException.class, () -> invoke("claimIdempotency",
                connection(new SQLException("duplicate", "23505"), Map.of("intent_hash", "different")),
                "operation", UUID.randomUUID(), "idempotency-key", "hash", UUID.randomUUID()));
        assertEquals(HttpStatus.CONFLICT, conflict.status());
    }

    @Test
    void idempotencyInsertFailureDoesNotInventSuccessfulResponse() {
        for (String state : new String[] {"23505", "08006"}) {
            SQLException failure = new SQLException("insert failed", state);
            assertEquals(failure, assertThrows(SQLException.class, () -> invoke("claimIdempotency",
                    connection(failure, Map.of()), "operation", UUID.randomUUID(), "idempotency-key", "hash",
                    UUID.randomUUID())));
        }
    }

    @Test
    void missingRecordsFailClosedAfterConcurrentDeletion() throws Throwable {
        Connection connection = connection(null, Map.of());
        for (String helper : new String[] {"existingIntentHash", "findVerification"}) {
            PrivacyRuntimeException exception = assertThrows(PrivacyRuntimeException.class,
                    () -> invoke(helper, connection, UUID.randomUUID()));
            assertEquals(HttpStatus.NOT_FOUND, exception.status());
        }
        Object principal = invoke("principal", Authentication.build("subject", List.of(), Map.of("iss", "issuer")));
        PrivacyRuntimeException exception = assertThrows(PrivacyRuntimeException.class,
                () -> invoke("findVerificationByChallenge", connection, UUID.randomUUID(), principal, UUID.randomUUID()));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, exception.status());
    }

    @Test
    void requestInsertConflictRejectsMissingOrChangedConcurrentIntent() {
        UUID institution = UUID.randomUUID();
        Authentication subject = Authentication.build("subject", List.of(), Map.of("iss", "issuer",
                "institution_id", institution.toString()));
        for (boolean disappeared : new boolean[] {true, false}) {
            AtomicInteger requestReads = new AtomicInteger();
            Connection connection = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                        if (!method.getName().equals("prepareStatement")) return null;
                        String sql = args[0].toString();
                        return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                                new Class<?>[] {PreparedStatement.class}, (statement, operation, parameters) -> {
                                    if (operation.getName().equals("executeUpdate")) return 0;
                                    if (!operation.getName().equals("executeQuery")) return null;
                                    boolean hasRow = !sql.contains("from privacy_requests where operation")
                                            || (requestReads.getAndIncrement() > 0 && !disappeared);
                                    AtomicInteger reads = new AtomicInteger();
                                    return Proxy.newProxyInstance(ResultSet.class.getClassLoader(),
                                            new Class<?>[] {ResultSet.class}, (result, getter, columns) -> switch (getter.getName()) {
                                                case "next" -> reads.getAndIncrement() == 0 && hasRow;
                                                case "getObject" -> institution;
                                                case "getString" -> "different-intent";
                                                case "getTimestamp" -> "completed_at".equals(columns[0]) ? null
                                                        : Timestamp.from(Instant.now());
                                                default -> null;
                                            });
                                });
                    });
            DataSource source = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                    new Class<?>[] {DataSource.class}, (proxy, method, args) -> connection);
            PrivacyRuntimeService runtime = new PrivacyRuntimeService(source, Clock.systemUTC(), "keycloak");
            PrivacyRuntimeException exception = assertThrows(PrivacyRuntimeException.class, () -> runtime.submit(
                    PrivacyOperations.RequestType.ACCESS, new PrivacyDtos.RequestCommand(institution, UUID.randomUUID()),
                    "concurrent-key", subject, UUID.randomUUID()));
            assertEquals(HttpStatus.CONFLICT, exception.status());
        }
    }

    private Object invoke(String name, Object... args) throws Throwable {
        for (Method method : PrivacyRuntimeService.class.getDeclaredMethods()) {
            if (method.getName().equals(name)) {
                method.setAccessible(true);
                try {
                    return method.invoke(service, args);
                } catch (InvocationTargetException exception) {
                    throw exception.getCause();
                }
            }
        }
        throw new AssertionError(name);
    }

    private static Connection connection(SQLException insertFailure, Map<String, Object> collisionRow) {
        AtomicInteger queries = new AtomicInteger();
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("prepareStatement")) {
                        return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                                new Class<?>[] {PreparedStatement.class}, (statement, operation, parameters) -> {
                                    if (operation.getName().equals("executeQuery")) {
                                        Map<String, Object> row = queries.getAndIncrement() == 0 ? Map.of() : collisionRow;
                                        AtomicInteger next = new AtomicInteger();
                                        return Proxy.newProxyInstance(ResultSet.class.getClassLoader(),
                                                new Class<?>[] {ResultSet.class}, (result, getter, columns) -> switch (getter.getName()) {
                                                    case "next" -> next.getAndIncrement() == 0 && !row.isEmpty();
                                                    case "getString", "getObject" -> row.get(columns[0]);
                                                    default -> null;
                                                });
                                    }
                                    if (operation.getName().equals("executeUpdate")) throw insertFailure;
                                    return null;
                                });
                    }
                    return null;
                });
    }
}
