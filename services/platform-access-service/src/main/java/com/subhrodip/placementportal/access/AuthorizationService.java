package com.subhrodip.placementportal.access;

import io.micronaut.context.annotation.Value;
import io.micronaut.security.authentication.Authentication;
import jakarta.transaction.Transactional;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Singleton
public class AuthorizationService {
    private static final String PROJECTION_CONSUMER = "platform-access-authorization";
    private static final List<String> REQUIRED_PROJECTION_STREAMS = List.of("membership", "role", "permission");
    private static final Duration MAX_PROJECTION_AGE = Duration.ofMinutes(5);

    private final DataSource dataSource;
    private final String mfaAssuranceSource;

    public AuthorizationService(DataSource dataSource,
                                @Value("${MFA_ASSURANCE_SOURCE}") String mfaAssuranceSource) {
        this.dataSource = dataSource;
        if (mfaAssuranceSource == null || mfaAssuranceSource.isBlank()) {
            throw new IllegalStateException("MFA assurance source must be configured");
        }
        this.mfaAssuranceSource = mfaAssuranceSource;
    }

    public Principal principal(Authentication authentication) {
        String issuer = stringAttribute(authentication, "iss");
        String subject = authentication.getName();
        if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank()) {
            throw new AccessDeniedException(PlatformError.INVALID_TOKEN);
        }
        boolean superAdmin = hasPlatformSuperAdminRole(authentication);
        String mfa = stringAttribute(authentication, "mfa_assurance");
        String source = stringAttribute(authentication, "mfa_assurance_source");
        Principal principal = new Principal(issuer, subject, superAdmin,
                "MFA_RECENT".equals(mfa) && mfaAssuranceSource.equals(source));
        ensurePrincipal(principal);
        return principal;
    }

    public void requireGlobalMutation(Authentication authentication, String reason) {
        AccessReasonValidator.requireValid(reason);
        Principal principal = principal(authentication);
        requireGlobal(principal);
    }

    public void requireGlobalRead(Authentication authentication, String reason) {
        AccessReasonValidator.requireValid(reason);
        Principal principal = principal(authentication);
        requireGlobal(principal);
    }

    private static void requireGlobal(Principal principal) {
        if (!principal.superAdmin()) {
            throw new AccessDeniedException(PlatformError.AUTHORIZATION_DENIED);
        }
        if (!principal.mfaRecent()) {
            throw new AccessDeniedException(PlatformError.MFA_REQUIRED);
        }
    }

    @Transactional
    public void requireInstitutionRead(Authentication authentication, UUID institutionId, String reason) {
        AccessReasonValidator.requireValid(reason);
        Principal principal = principal(authentication);
        if (principal.superAdmin()) {
            if (!principal.mfaRecent()) {
                throw new AccessDeniedException(PlatformError.MFA_REQUIRED);
            }
            requireActiveInstitution(institutionId);
            return;
        }
        if (!hasMembership(principal, institutionId, "topology.read")) {
            throw new AccessDeniedException(PlatformError.RESOURCE_HIDDEN);
        }
    }

    @Transactional
    public void requireInstitutionMutation(Authentication authentication, UUID institutionId, String reason) {
        AccessReasonValidator.requireValid(reason);
        Principal principal = principal(authentication);
        if (principal.superAdmin()) {
            if (!principal.mfaRecent()) {
                throw new AccessDeniedException(PlatformError.MFA_REQUIRED);
            }
            requireActiveInstitution(institutionId);
            return;
        }
        if (!hasMembership(principal, institutionId, "topology.mutate")) {
            throw new AccessDeniedException(PlatformError.AUTHORIZATION_DENIED);
        }
    }

    @Transactional
    public void requireRelationshipMutation(Authentication authentication, UUID sourceInstitutionId,
                                            UUID targetInstitutionId, String reason) {
        AccessReasonValidator.requireValid(reason);
        Principal principal = principal(authentication);
        if (principal.superAdmin()) {
            if (!principal.mfaRecent()) {
                throw new AccessDeniedException(PlatformError.MFA_REQUIRED);
            }
            requireActiveInstitution(sourceInstitutionId);
            requireActiveInstitution(targetInstitutionId);
            return;
        }
        if (!hasMembership(principal, sourceInstitutionId, "topology.mutate")
                || !hasMembership(principal, targetInstitutionId, "topology.mutate")) {
            throw new AccessDeniedException(PlatformError.AUTHORIZATION_DENIED);
        }
    }

    @Transactional
    public boolean hasInstitutionMembership(Authentication authentication, UUID institutionId) {
        Principal principal = principal(authentication);
        return principal.superAdmin()
                ? principal.mfaRecent() && isActiveInstitution(institutionId)
                : hasMembership(principal, institutionId, "topology.read");
    }

    private void requireActiveInstitution(UUID institutionId) {
        if (!isActiveInstitution(institutionId)) {
            throw new AccessDeniedException(PlatformError.INSTITUTION_INACTIVE);
        }
    }

    private boolean isActiveInstitution(UUID institutionId) {
        if (institutionId == null) {
            return false;
        }
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "select active from institutions where institution_id = ?")) {
            statement.setObject(1, institutionId);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() && resultSet.getBoolean("active");
            }
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
    }

    private boolean hasMembership(Principal principal, UUID institutionId, String capability) {
        String sql = """
                select 1
                from principals p
                join memberships m on m.principal_id = p.principal_id
                join institutions institution on institution.institution_id = m.institution_id and institution.active
                join roles r on r.role_id = m.role_id and r.active
                join role_permissions rp on rp.role_id = r.role_id
                join permissions permission on permission.permission_id = rp.permission_id and permission.active
                where p.issuer = ? and p.subject = ? and m.institution_id = ? and m.active and permission.capability = ?
                limit 1
                """;
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            boolean membership = false;
            if (projectionIsFresh(connection)) {
                statement.setString(1, principal.issuer());
                statement.setString(2, principal.subject());
                statement.setObject(3, institutionId);
                statement.setString(4, capability);
                try (ResultSet resultSet = statement.executeQuery()) {
                    membership = resultSet.next();
                }
            }
            return membership;
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
    }

    private boolean projectionIsFresh(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select count(*) from authorization_projection_watermarks "
                        + "where consumer = ? and stream in (?, ?, ?) and updated_at >= ?")) {
            statement.setString(1, PROJECTION_CONSUMER);
            for (int index = 0; index < REQUIRED_PROJECTION_STREAMS.size(); index++) {
                statement.setString(index + 2, REQUIRED_PROJECTION_STREAMS.get(index));
            }
            statement.setTimestamp(5, Timestamp.from(Instant.now().minus(MAX_PROJECTION_AGE)));
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() && resultSet.getInt(1) == REQUIRED_PROJECTION_STREAMS.size();
            }
        }
    }

    private void ensurePrincipal(Principal principal) {
        String sql = "insert into principals(principal_id, issuer, subject, created_at) values (?, ?, ?, now()) on conflict (issuer, subject) do nothing";
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setString(2, principal.issuer());
            statement.setString(3, principal.subject());
            statement.executeUpdate();
        } catch (SQLException e) {
            throw new PlatformException(PlatformError.DATABASE_UNAVAILABLE, e);
        }
    }

    private static String stringAttribute(Authentication authentication, String key) {
        Object value = authentication.getAttributes().get(key);
        return value == null ? null : value.toString();
    }

    private static boolean hasPlatformSuperAdminRole(Authentication authentication) {
        if (authentication.getRoles().stream().anyMatch("platform-super-admin"::equals)) {
            return true;
        }
        Object realmAccess = authentication.getAttributes().get("realm_access");
        if (!(realmAccess instanceof Map<?, ?> claims)) {
            return false;
        }
        Object roles = claims.get("roles");
        if (!(roles instanceof Collection<?> values)) {
            return false;
        }
        return values.stream().anyMatch("platform-super-admin"::equals);
    }

    public record Principal(String issuer, String subject, boolean superAdmin, boolean mfaRecent) {
    }

    public static final class AccessDeniedException extends PlatformException {
        private static final long serialVersionUID = 1L;

        public AccessDeniedException(PlatformError error) {
            super(error);
        }
    }
}
