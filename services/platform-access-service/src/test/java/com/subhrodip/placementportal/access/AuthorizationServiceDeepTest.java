package com.subhrodip.placementportal.access;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthorizationServiceDeepTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000091");
    private static final String SOURCE = "synthetic-assurance";

    @Test
    void scopesMembershipAndFreshnessQueriesToTrustedIdentityAndRequiredCapability() {
        Jdbc jdbc = new Jdbc();
        Instant before = Instant.now().minusSeconds(300);
        AuthorizationService service = new AuthorizationService(jdbc.dataSource(), SOURCE);

        service.requireInstitutionMutation(authentication(false), INSTITUTION, "synthetic mutation");

        assertEquals("https://synthetic.example", jdbc.bindings.get(0).get(2));
        assertEquals("synthetic-subject", jdbc.bindings.get(0).get(3));
        assertInstanceOf(UUID.class, jdbc.bindings.get(0).get(1));
        assertEquals(Map.of(1, "https://synthetic.example", 2, "synthetic-subject",
                3, INSTITUTION, 4, "topology.mutate"), jdbc.bindings.get(1));
        Map<Integer, Object> watermark = jdbc.bindings.get(2);
        assertEquals("platform-access-authorization", watermark.get(1));
        assertEquals(List.of("membership", "role", "permission"),
                List.of(watermark.get(2), watermark.get(3), watermark.get(4)));
        Instant cutoff = ((Timestamp) watermark.get(5)).toInstant();
        assertTrue(!cutoff.isBefore(before) && !cutoff.isAfter(Instant.now().minusSeconds(300)));
        assertTrue(jdbc.sql.get(1).contains("institution.active"));
        assertTrue(jdbc.sql.get(1).contains("r.active"));
        assertTrue(jdbc.sql.get(1).contains("permission.active"));
        assertTrue(jdbc.sql.get(1).contains("m.active"));
    }

    @Test
    void activeInstitutionLookupFailureCannotAuthorizeProvider() {
        Jdbc jdbc = new Jdbc();
        jdbc.failureSql = "select active";
        AuthorizationService service = new AuthorizationService(jdbc.dataSource(), SOURCE);

        PlatformException failure = assertThrows(PlatformException.class,
                () -> service.requireInstitutionRead(authentication(true), INSTITUTION, "synthetic read"));

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, failure.error());
        assertInstanceOf(SQLException.class, failure.getCause());
    }

    @Test
    void projectionLookupFailureCannotAuthorizeMembership() {
        Jdbc jdbc = new Jdbc();
        jdbc.failureSql = "authorization_projection_watermarks";
        AuthorizationService service = new AuthorizationService(jdbc.dataSource(), SOURCE);

        PlatformException failure = assertThrows(PlatformException.class,
                () -> service.hasInstitutionMembership(authentication(false), INSTITUTION));

        assertEquals(PlatformError.DATABASE_UNAVAILABLE, failure.error());
        assertInstanceOf(SQLException.class, failure.getCause());
    }

    private static Authentication authentication(boolean admin) {
        return Authentication.build("synthetic-subject", admin ? List.of("platform-super-admin") : List.of(),
                Map.of("iss", "https://synthetic.example", "email", "unused@example.test",
                        "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", SOURCE));
    }

    private static final class Jdbc {
        final List<String> sql = new ArrayList<>();
        final List<Map<Integer, Object>> bindings = new ArrayList<>();
        String failureSql;

        DataSource dataSource() {
            return AuditJdbcFixture.proxy(DataSource.class, (proxy, method, args) ->
                    method.getName().equals("getConnection") ? connection() : null);
        }

        private Connection connection() {
            return AuditJdbcFixture.proxy(Connection.class, (proxy, method, args) -> {
                if (!method.getName().equals("prepareStatement")) return null;
                String query = (String) args[0];
                sql.add(query);
                Map<Integer, Object> parameters = new HashMap<>();
                bindings.add(parameters);
                return AuditJdbcFixture.proxy(PreparedStatement.class, (statement, operation, values) -> {
                    if (operation.getName().startsWith("set")) parameters.put((Integer) values[0], values[1]);
                    if (operation.getName().equals("executeUpdate")) return 1;
                    if (operation.getName().equals("executeQuery")) {
                        if (failureSql != null && query.contains(failureSql)) throw new SQLException("synthetic outage");
                        return AuditJdbcFixture.proxy(ResultSet.class, (result, getter, columns) -> switch (getter.getName()) {
                            case "next", "getBoolean" -> true;
                            case "getInt" -> 3;
                            default -> null;
                        });
                    }
                    return null;
                });
            });
        }
    }
}
