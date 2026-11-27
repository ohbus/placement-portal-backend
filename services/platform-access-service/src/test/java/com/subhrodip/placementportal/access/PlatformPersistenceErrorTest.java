package com.subhrodip.placementportal.access;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.GovernedException;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlatformPersistenceErrorTest {
    private static final Authentication ADMIN = Authentication.build(
            "subject-123", List.of("platform-super-admin"),
            Map.of("iss", "https://issuer.example", "mfa_assurance", "MFA_RECENT",
                    "mfa_assurance_source", "synthetic-test-only"));

    @Test
    void mapsAuditDatabaseFailureToRetryableDatabaseUnavailable() {
        AuthorizationService authorization = authorizedWithoutDatabase();
        AuditSearchService service = new AuditSearchService(failingDataSource(), authorization);

        PlatformException exception = assertThrows(PlatformException.class,
                () -> service.search(ADMIN, 10, null,
                        "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", null, null,
                        null, null, null, null, null, null, "audit review", null, null));

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, exception.error());
        assertEquals(503, exception.error().status().getCode());
        assertTrue(exception.error().retryable());
    }

    @Test
    void mapsInstitutionDatabaseFailureToRetryableDatabaseUnavailable() {
        InstitutionService service = new InstitutionService(
                failingDataSource(), new ObjectMapper(), authorizedWithoutDatabase());

        PlatformException exception = assertThrows(PlatformException.class,
                () -> service.list(ADMIN, 10, null, "support review", null, null));

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, exception.error());
        assertEquals(503, exception.error().status().getCode());
        assertTrue(exception.error().retryable());
    }

    @Test
    void mapsAuditWriteFailureToRetryableDatabaseUnavailable() {
        AuditSearchService service = new AuditSearchService(
                failingDataSource(), authorizedWithoutDatabase());

        PlatformException exception = assertThrows(PlatformException.class,
                () -> service.recordDenied(ADMIN, "support review", UUID.randomUUID(), null));

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, exception.error());
        assertTrue(exception.error().retryable());
    }

    @Test
    void mapsAuthorizationDatabaseFailureToRetryableDatabaseUnavailable() {
        AuthorizationService service = new AuthorizationService(failingDataSource(), "synthetic-test-only");

        PlatformException exception = assertThrows(PlatformException.class,
                () -> service.principal(ADMIN));

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, exception.error());
        assertTrue(exception.error().retryable());
    }

    @Test
    void mapsAuthorizationProjectionDatabaseFailureToDatabaseUnavailable() {
        AuthorizationProjectionListener listener = new AuthorizationProjectionListener(
                failingDataSource(), new ObjectMapper(),
                new AuthorizationService(failingDataSource(), "synthetic-test-only"));

        GovernedException exception = assertThrows(GovernedException.class,
                () -> listener.membershipChanged("{\"id\":\"00000000-0000-0000-0000-000000000001\",\"data\":{}}"));

        assertEquals(ErrorCatalog.DATABASE_UNAVAILABLE, exception.definition());
    }

    @Test
    void mapsTopologyDatabaseFailureToRetryableDatabaseUnavailable() {
        TopologyService service = new TopologyService(
                failingDataSource(), new ObjectMapper(), authorizedWithoutDatabase());

        PlatformException exception = assertThrows(PlatformException.class,
                () -> service.listCampuses(ADMIN,
                        UUID.fromString("00000000-0000-0000-0000-000000000002"),
                        10, null, "support review", UUID.randomUUID(), null));

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, exception.error());
        assertTrue(exception.error().retryable());
    }

    private static AuthorizationService authorizedWithoutDatabase() {
        return new AuthorizationService(null, "synthetic-test-only") {
            @Override
            public Principal principal(Authentication authentication) {
                return new Principal("https://issuer.example", authentication.getName(), true, true);
            }

            @Override
            public void requireInstitutionRead(Authentication authentication, UUID institutionId, String reason) {
                // Let the topology service reach its failing datasource so this test covers persistence mapping.
            }
        };
    }

    private static DataSource failingDataSource() {
        return (DataSource) Proxy.newProxyInstance(
                PlatformPersistenceErrorTest.class.getClassLoader(),
                new Class<?>[]{DataSource.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("getConnection")) {
                        throw new SQLException("synthetic database details must stay internal");
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
