package com.subhrodip.placementportal.finance;

import io.micronaut.context.annotation.Value;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Singleton;

import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Singleton
final class FinanceAuthorization {
    private final String issuer;
    private final String audience;
    private final String mfaSource;

    FinanceAuthorization(@Value("${MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_ISSUER}") String issuer,
                         @Value("${MICRONAUT_SECURITY_TOKEN_JWT_CLAIMS_VALIDATORS_AUDIENCE}") String audience,
                         @Value("${MFA_ASSURANCE_SOURCE}") String mfaSource) {
        if (issuer == null || issuer.isBlank() || audience == null || audience.isBlank()
                || mfaSource == null || mfaSource.isBlank()) {
            throw new IllegalArgumentException("Finance identity trust configuration is required");
        }
        this.issuer = issuer;
        this.audience = audience;
        this.mfaSource = mfaSource;
    }

    void requireInstitution(Authentication authentication, UUID institutionId) {
        if (authentication == null || authentication.getName() == null
                || authentication.getName().isBlank() || institutionId == null) {
            throw new FinanceException(FinanceError.FORBIDDEN);
        }
        Map<String, Object> claims = authentication.getAttributes();
        Object audiences = claims.get("aud");
        if (!issuer.equals(claims.get("iss")) || !authentication.getName().equals(claims.get("sub"))
                || !(audience.equals(audiences)
                    || audiences instanceof Collection<?> values && values.contains(audience))
                || !institutionId.toString().equals(claims.get("institution_id"))) {
            throw new FinanceException(FinanceError.FORBIDDEN);
        }
    }

    void requireOperator(Authentication authentication, UUID institutionId, String reason) {
        requireInstitution(authentication, institutionId);
        if (reason == null || reason.isBlank() || !hasRole(authentication, "finance.operator")
                || !"MFA_RECENT".equals(authentication.getAttributes().get("mfa_assurance"))
                || !mfaSource.equals(authentication.getAttributes().get("mfa_assurance_source"))) {
            throw new FinanceException(FinanceError.FORBIDDEN);
        }
    }

    void requireCallback(Authentication authentication, UUID institutionId) {
        requireInstitution(authentication, institutionId);
        if (!hasRole(authentication, "finance.callback")
                || !"local".equals(authentication.getAttributes().get("payment_adapter"))) {
            throw new FinanceException(FinanceError.FORBIDDEN);
        }
    }

    void requireStudentOwner(Authentication authentication, UUID institutionId, UUID studentId) {
        requireInstitution(authentication, institutionId);
        if (studentId == null || !hasRole(authentication, "student")
                || !studentId.toString().equals(authentication.getAttributes().get("student_id"))) {
            throw new FinanceException(FinanceError.FORBIDDEN);
        }
    }

    void requirePaymentActor(Authentication authentication, UUID institutionId, UUID studentId, String reason) {
        requireInstitution(authentication, institutionId);
        if (hasRole(authentication, "student")) {
            requireStudentOwner(authentication, institutionId, studentId);
            return;
        }
        if (reason == null || reason.isBlank() || !hasRole(authentication, "finance.operator")
                || !"MFA_RECENT".equals(authentication.getAttributes().get("mfa_assurance"))
                || !mfaSource.equals(authentication.getAttributes().get("mfa_assurance_source"))) {
            throw new FinanceException(FinanceError.FORBIDDEN);
        }
    }

    private static boolean hasRole(Authentication authentication, String role) {
        String normalized = "ROLE_" + role.toUpperCase(Locale.ROOT).replace('-', '_').replace('.', '_');
        if (authentication.getRoles().contains(role) || authentication.getRoles().contains(normalized)) return true;
        Object direct = authentication.getAttributes().get("roles");
        if (containsRole(direct, role, normalized)) return true;
        Object realmAccess = authentication.getAttributes().get("realm_access");
        return realmAccess instanceof Map<?, ?> claims && containsRole(claims.get("roles"), role, normalized);
    }

    private static boolean containsRole(Object value, String role, String normalized) {
        if (value instanceof Collection<?> values) {
            return values.stream().map(String::valueOf).anyMatch(item -> item.equals(role) || item.equals(normalized));
        }
        return value != null && (value.toString().equals(role) || value.toString().equals(normalized));
    }
}
