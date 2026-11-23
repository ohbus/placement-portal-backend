package com.subhrodip.placementportal.access;

import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;

@Singleton
public final class AuthorizationService {
    private final DataSource dataSource;

    public AuthorizationService(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public Principal principal(Authentication authentication) {
        String issuer = stringAttribute(authentication, "iss", "unknown");
        String subject = authentication.getName();
        boolean superAdmin = authentication.getRoles().stream().anyMatch("platform-super-admin"::equals);
        String mfa = stringAttribute(authentication, "mfa_assurance", stringAttribute(authentication, "acr", ""));
        Principal principal = new Principal(issuer, subject, superAdmin,
                "MFA_RECENT".equals(mfa) || "mfa".equalsIgnoreCase(mfa) || "2".equals(mfa));
        ensurePrincipal(principal);
        return principal;
    }

    public void requireGlobalMutation(Authentication authentication, String reason) {
        Principal principal = principal(authentication);
        if (!principal.superAdmin() || !principal.mfaRecent() || reason == null || reason.isBlank()) {
            throw new AccessDeniedException("global administration requires platform super-admin MFA and reason");
        }
    }

    public void requireInstitutionRead(Authentication authentication, UUID institutionId, String reason) {
        Principal principal = principal(authentication);
        if (principal.superAdmin()) {
            if (!principal.mfaRecent() || reason == null || reason.isBlank()) {
                throw new AccessDeniedException("global institution access requires recent MFA and reason");
            }
            return;
        }
        if (!hasMembership(principal, institutionId, "topology.read")) {
            throw new AccessDeniedException("institution scope denied");
        }
    }

    public boolean hasInstitutionMembership(Authentication authentication, UUID institutionId) {
        Principal principal = principal(authentication);
        return principal.superAdmin() && principal.mfaRecent() || hasMembership(principal, institutionId, "topology.read");
    }

    private boolean hasMembership(Principal principal, UUID institutionId, String capability) {
        String sql = """
                select 1
                from principals p
                join memberships m on m.principal_id = p.principal_id
                join roles r on r.role_id = m.role_id and r.active
                join role_permissions rp on rp.role_id = r.role_id
                join permissions permission on permission.permission_id = rp.permission_id and permission.active
                where p.issuer = ? and p.subject = ? and m.institution_id = ? and m.active and permission.capability = ?
                limit 1
                """;
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, principal.issuer());
            statement.setString(2, principal.subject());
            statement.setObject(3, institutionId);
            statement.setString(4, capability);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("authorization lookup failed", e);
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
            throw new IllegalStateException("principal mapping failed", e);
        }
    }

    private static String stringAttribute(Authentication authentication, String key, String fallback) {
        Object value = authentication.getAttributes().get(key);
        return value == null ? fallback : value.toString();
    }

    public record Principal(String issuer, String subject, boolean superAdmin, boolean mfaRecent) {
    }

    public static final class AccessDeniedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public AccessDeniedException(String message) {
            super(message);
        }
    }
}
