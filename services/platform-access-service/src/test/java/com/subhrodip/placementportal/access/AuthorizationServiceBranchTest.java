package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.ErrorDefinition;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthorizationServiceBranchTest {
    private static final String ISSUER = "https://synthetic-issuer";
    private static final String SOURCE = "synthetic-test-only";
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000011");

    @Test
    void globalReadAndMutationRequireSuperAdminRecentMfaAndReason() {
        AuthorizationService service = service(true, true, true);
        Authentication admin = authentication("admin", true, true);

        assertDoesNotThrow(() -> service.requireGlobalRead(admin, "synthetic read"));
        assertDoesNotThrow(() -> service.requireGlobalMutation(admin, "synthetic mutate"));
        assertDenied(() -> service.requireGlobalRead(authentication("user", false, true), "synthetic read"),
                ErrorCatalog.ACCESS_DENIED);
        assertDenied(() -> service.requireGlobalRead(authentication("admin", true, false), "synthetic read"),
                ErrorCatalog.MFA_REQUIRED);
    }

    @Test
    void superAdminInstitutionAccessRequiresActiveInstitution() {
        AuthorizationService service = service(true, true, true);
        Authentication admin = authentication("admin", true, true);

        assertDoesNotThrow(() -> service.requireInstitutionRead(admin, INSTITUTION, "synthetic read"));
        assertDoesNotThrow(() -> service.requireInstitutionMutation(admin, INSTITUTION, "synthetic mutate"));
        assertDoesNotThrow(() -> service.requireRelationshipMutation(admin, INSTITUTION,
                UUID.fromString("00000000-0000-0000-0000-000000000012"), "synthetic relationship"));

        AuthorizationService inactive = service(false, true, true);
        assertDenied(() -> inactive.requireInstitutionRead(admin, INSTITUTION, "synthetic read"),
                ErrorCatalog.INACTIVE_AUTHORITY);
        assertFalse(inactive.hasInstitutionMembership(admin, INSTITUTION));
        AuthorizationService missing = new AuthorizationService(dataSourceWithProjectionCount(3), SOURCE);
        assertFalse(missing.hasInstitutionMembership(admin, INSTITUTION));

        AuthorizationService stale = service(true, false, true);
        assertDenied(() -> stale.requireInstitutionRead(authentication("admin", true, false), INSTITUTION,
                "synthetic read"), PlatformError.MFA_REQUIRED.definition());
        assertFalse(stale.hasInstitutionMembership(authentication("admin", true, false), INSTITUTION));
        assertDenied(() -> service(true, true, true).requireInstitutionMutation(
                authentication("admin", true, false), INSTITUTION, "synthetic mutate"),
                PlatformError.MFA_REQUIRED.definition());
        assertDenied(() -> service(true, true, true).requireRelationshipMutation(
                authentication("admin", true, false), INSTITUTION, INSTITUTION, "synthetic relationship"),
                PlatformError.MFA_REQUIRED.definition());
        assertTrue(service(true, true, true).hasInstitutionMembership(admin, INSTITUTION));
    }

    @Test
    void ordinaryMembersAreAuthorizedOnlyForFreshScopedMemberships() {
        AuthorizationService service = service(true, true, true);
        Authentication user = authentication("user", false, true);

        assertDoesNotThrow(() -> service.requireInstitutionRead(user, INSTITUTION, "synthetic read"));
        assertDoesNotThrow(() -> service.requireInstitutionMutation(user, INSTITUTION, "synthetic mutate"));
        assertTrue(service.hasInstitutionMembership(user, INSTITUTION));

        AuthorizationService denied = service(true, true, false);
        assertDenied(() -> denied.requireInstitutionRead(user, INSTITUTION, "synthetic read"),
                ErrorCatalog.RESOURCE_HIDDEN);
        assertDenied(() -> denied.requireInstitutionMutation(user, INSTITUTION, "synthetic mutate"),
                PlatformError.AUTHORIZATION_DENIED.definition());
        assertFalse(denied.hasInstitutionMembership(user, INSTITUTION));
    }

    @Test
    void relationshipMutationRequiresBothInstitutionMemberships() {
        UUID second = UUID.fromString("00000000-0000-0000-0000-000000000012");
        Authentication user = authentication("user", false, true);

        assertDoesNotThrow(() -> service(true, true, true).requireRelationshipMutation(
                user, INSTITUTION, second, "synthetic relationship"));
        assertDenied(() -> service(true, true, false).requireRelationshipMutation(
                user, INSTITUTION, second, "synthetic relationship"), PlatformError.AUTHORIZATION_DENIED.definition());

        AuthorizationService secondDenied = new AuthorizationService(sequentialMembershipDataSource(), SOURCE);
        assertDenied(() -> secondDenied.requireRelationshipMutation(
                user, INSTITUTION, second, "synthetic relationship"), PlatformError.AUTHORIZATION_DENIED.definition());
    }

    @Test
    void nullInstitutionAndUnavailableDatabaseFailClosed() {
        AuthorizationService service = service(true, true, true);
        assertFalse(service.hasInstitutionMembership(authentication("admin", true, true), null));
        assertDenied(() -> service.requireInstitutionRead(authentication("admin", true, true), null,
                "synthetic read"), PlatformError.INSTITUTION_INACTIVE.definition());

        AuthorizationService unavailable = new AuthorizationService(failingDataSource(), SOURCE);
        assertThrows(PlatformException.class,
                () -> unavailable.hasInstitutionMembership(authentication("user", false, true), INSTITUTION));
    }

    @Test
    void realmRoleClaimsMustBeCollectionsOfExpectedRole() {
        AuthorizationService service = service(true, true, true);
        Authentication scalar = Authentication.build("user", List.of(), Map.of(
                "iss", ISSUER, "realm_access", "platform-super-admin"));
        Authentication scalarRoles = Authentication.build("user", List.of(), Map.of(
                "iss", ISSUER, "realm_access", Map.of("roles", "platform-super-admin")));

        assertFalse(service.principal(scalar).superAdmin());
        assertFalse(service.principal(scalarRoles).superAdmin());
    }

    @Test
    void blankIdentityAttributesAreRejected() {
        AuthorizationService service = service(true, true, true);
        assertThrows(AuthorizationService.AccessDeniedException.class,
                () -> service.principal(Authentication.build("user", List.of(), Map.of("iss", " "))));
        assertThrows(AuthorizationService.AccessDeniedException.class,
                () -> service.principal(Authentication.build(" ", List.of(), Map.of("iss", ISSUER))));
        assertThrows(IllegalStateException.class, () -> new AuthorizationService(noopDataSource(), null));

        Authentication nullSubject = new Authentication() {
            @Override public String getName() { return null; }
            @Override public Map<String, Object> getAttributes() { return Map.of("iss", ISSUER); }
        };
        assertThrows(AuthorizationService.AccessDeniedException.class, () -> service.principal(nullSubject));
    }

    @Test
    void projectionCountMustBeCompleteAndMembershipDatabaseErrorsDeny() {
        Authentication user = authentication("user", false, true);
        AuthorizationService incomplete = new AuthorizationService(dataSourceWithProjectionCount(2), SOURCE);
        assertFalse(incomplete.hasInstitutionMembership(user, INSTITUTION));
        assertFalse(service(true, false, true).hasInstitutionMembership(user, INSTITUTION));

        AuthorizationService failingMembership = new AuthorizationService(failingMembershipDataSource(), SOURCE);
        assertThrows(PlatformException.class, () -> failingMembership.hasInstitutionMembership(user, INSTITUTION));
    }

    @Test
    void blankMfaSourceConfigurationIsRejected() {
        assertThrows(IllegalStateException.class, () -> new AuthorizationService(noopDataSource(), " "));
    }

    private static AuthorizationService service(boolean active, boolean fresh, boolean membership) {
        return new AuthorizationService(dataSource(active, fresh, membership), SOURCE);
    }

    private static Authentication authentication(String subject, boolean admin, boolean mfa) {
        return Authentication.build(subject, admin ? List.of("platform-super-admin") : List.of(), Map.of(
                "iss", ISSUER,
                "mfa_assurance", mfa ? "MFA_RECENT" : "MFA_REQUIRED",
                "mfa_assurance_source", SOURCE));
    }

    private static DataSource dataSource(boolean active, boolean fresh, boolean membership) {
        return (DataSource) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> method.getName().equals("getConnection")
                        ? connection(active, fresh, membership) : defaultValue(method.getReturnType()));
    }

    private static DataSource failingDataSource() {
        return (DataSource) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getConnection")) throw new SQLException("synthetic outage");
                    return defaultValue(method.getReturnType());
                });
    }

    private static DataSource noopDataSource() {
        return dataSource(true, true, true);
    }

    private static DataSource dataSourceWithProjectionCount(int count) {
        return (DataSource) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> method.getName().equals("getConnection")
                        ? connectionWithProjectionCount(count) : defaultValue(method.getReturnType()));
    }

    private static Connection connectionWithProjectionCount(int count) {
        return (Connection) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> method.getName().equals("prepareStatement")
                        ? countStatement((String) args[0], count) : defaultValue(method.getReturnType()));
    }

    private static PreparedStatement countStatement(String sql, int count) {
        return (PreparedStatement) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
                    if (method.getName().equals("executeUpdate")) return 1;
                    if (method.getName().equals("executeQuery")) {
                        boolean row = sql.contains("authorization_projection_watermarks") || sql.contains("from principals");
                        return resultSet(sql, row, true, true, true, count);
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static DataSource failingMembershipDataSource() {
        return (DataSource) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> method.getName().equals("getConnection")
                        ? failingMembershipConnection() : defaultValue(method.getReturnType()));
    }

    private static Connection failingMembershipConnection() {
        return (Connection) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> method.getName().equals("prepareStatement")
                        ? failingMembershipStatement((String) args[0]) : defaultValue(method.getReturnType()));
    }

    private static PreparedStatement failingMembershipStatement(String sql) {
        return (PreparedStatement) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
                    if (method.getName().equals("executeUpdate")) return 1;
                    if (method.getName().equals("executeQuery") && sql.contains("authorization_projection_watermarks")) {
                        return resultSet(sql, true, true, true, true);
                    }
                    if (method.getName().equals("executeQuery")) throw new SQLException("synthetic membership outage");
                    return defaultValue(method.getReturnType());
                });
    }

    private static DataSource sequentialMembershipDataSource() {
        AtomicInteger membershipQueries = new AtomicInteger();
        return (DataSource) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> method.getName().equals("getConnection")
                        ? sequentialConnection(membershipQueries) : defaultValue(method.getReturnType()));
    }

    private static Connection sequentialConnection(AtomicInteger membershipQueries) {
        return (Connection) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> method.getName().equals("prepareStatement")
                        ? sequentialStatement((String) args[0], membershipQueries)
                        : defaultValue(method.getReturnType()));
    }

    private static PreparedStatement sequentialStatement(String sql, AtomicInteger membershipQueries) {
        return (PreparedStatement) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
                    if (method.getName().equals("executeUpdate")) return 1;
                    if (method.getName().equals("executeQuery")) {
                        boolean row = sql.contains("authorization_projection_watermarks")
                                || (sql.contains("from principals") && membershipQueries.incrementAndGet() == 1);
                        return resultSet(sql, row, true, true, row);
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static Connection connection(boolean active, boolean fresh, boolean membership) {
        return (Connection) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> method.getName().equals("prepareStatement")
                        ? statement((String) args[0], active, fresh, membership)
                        : defaultValue(method.getReturnType()));
    }

    private static PreparedStatement statement(String sql, boolean active, boolean fresh, boolean membership) {
        return (PreparedStatement) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
                    if (method.getName().equals("executeUpdate")) return 1;
                    if (method.getName().equals("executeQuery")) {
                        boolean row = sql.contains("authorization_projection_watermarks") ? fresh
                                : sql.contains("from principals") ? membership : true;
                        return resultSet(sql, row, active, fresh, membership);
                    }
                    return defaultValue(method.getReturnType());
                });
    }

    private static ResultSet resultSet(String sql, boolean row, boolean active, boolean fresh, boolean membership) {
        return resultSet(sql, row, active, fresh, membership, fresh ? 3 : 0);
    }

    private static ResultSet resultSet(String sql, boolean row, boolean active, boolean fresh, boolean membership,
                                       int projectionCount) {
        return (ResultSet) Proxy.newProxyInstance(AuthorizationServiceBranchTest.class.getClassLoader(),
                new Class<?>[]{ResultSet.class}, (proxy, method, args) -> {
                    if (method.getName().equals("next")) return row;
                    if (method.getName().equals("getBoolean")) return active;
                    if (method.getName().equals("getInt")) return projectionCount;
                    return defaultValue(method.getReturnType());
                });
    }

    private static void assertDenied(Executable operation, ErrorDefinition definition) {
        AuthorizationService.AccessDeniedException exception = assertThrows(
                AuthorizationService.AccessDeniedException.class, operation::run);
        assertEquals(definition, exception.error().definition());
    }

    @FunctionalInterface
    private interface Executable {
        void run();
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == char.class) return '\0';
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0F;
        if (type == double.class) return 0D;
        return null;
    }
}
