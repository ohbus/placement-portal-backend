package com.subhrodip.placementportal.admin;

import io.micronaut.context.annotation.Value;
import io.micronaut.context.env.Environment;
import io.micronaut.security.authentication.Authentication;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.UUID;

@Singleton
public final class AdminAuthorization {
    private final String mfaAssuranceSource;

    public AdminAuthorization() {
        this("");
    }

    @Inject
    AdminAuthorization(@Value("${placementportal.security.mfa-assurance-source}") String mfaAssuranceSource,
                       Environment environment) {
        this(mfaAssuranceSource, environment.getActiveNames().contains("local"));
    }

    AdminAuthorization(String mfaAssuranceSource) {
        this(mfaAssuranceSource, false);
    }

    AdminAuthorization(String mfaAssuranceSource, boolean local) {
        this.mfaAssuranceSource = "authenticator-backed".equals(mfaAssuranceSource)
                || (local && "synthetic-test-only".equals(mfaAssuranceSource)) ? mfaAssuranceSource : "";
    }

    public boolean canRead(Authentication authentication, UUID institutionId, String reason) {
        if (authentication == null || !hasProviderRole(authentication)) {
            return false;
        }
        if (institutionId == null) {
            return hasRole(authentication, "platform-super-admin") && !blank(reason) && hasMfa(authentication);
        }
        String claim = String.valueOf(authentication.getAttributes().getOrDefault("institution_id", ""));
        boolean global = hasRole(authentication, "platform-super-admin");
        return global ? !blank(reason) && hasMfa(authentication) : institutionId.toString().equals(claim);
    }

    String mfaAssurance(Authentication authentication) {
        return hasMfa(authentication) ? "MFA_RECENT" : "MFA_REQUIRED";
    }

    public String visibleScope(Authentication authentication, UUID institutionId) {
        if (authentication == null || !hasProviderRole(authentication)) {
            return "DENIED";
        }
        if (institutionId == null) {
            return hasRole(authentication, "platform-super-admin") ? "GLOBAL_PROVIDER" : "DENIED";
        }
        String claim = String.valueOf(authentication.getAttributes().getOrDefault("institution_id", ""));
        return institutionId.toString().equals(claim) || hasRole(authentication, "platform-super-admin")
                ? institutionId.toString() : "DENIED";
    }

    public boolean canReplay(Authentication authentication, String reason, String idempotencyKey) {
        return canReplay(authentication, reason, idempotencyKey, "GLOBAL_PROVIDER", null);
    }

    public boolean canReplay(Authentication authentication, String reason, String idempotencyKey,
                             String scope, UUID institutionId) {
        if (authentication == null || !validIdentity(authentication)
                || !"MFA_RECENT".equals(authentication.getAttributes().get("mfa_assurance"))
                || mfaAssuranceSource.isBlank()
                || !mfaAssuranceSource.equals(authentication.getAttributes().get("mfa_assurance_source"))
                || blank(reason) || reason.length() > 500
                || blank(idempotencyKey) || idempotencyKey.length() < 8 || idempotencyKey.length() > 128) {
            return false;
        }
        if ("GLOBAL_PROVIDER".equals(scope)) {
            return institutionId == null && hasRole(authentication, "platform-super-admin");
        }
        if (!"INSTITUTION".equals(scope) || institutionId == null || !hasProviderRole(authentication)) {
            return false;
        }
        return institutionId.toString().equals(String.valueOf(
                authentication.getAttributes().getOrDefault("institution_id", "")));
    }

    private static boolean validIdentity(Authentication authentication) {
        return authentication.getAttributes().get("iss") instanceof String issuer
                && !issuer.isBlank() && issuer.length() <= 500
                && !blank(authentication.getName()) && authentication.getName().length() <= 500;
    }

    private static boolean hasProviderRole(Authentication authentication) {
        return hasRole(authentication, "platform-super-admin") || hasRole(authentication, "institution-operator");
    }

    private static boolean hasRole(Authentication authentication, String expected) {
        return authentication.getRoles().stream().anyMatch(role ->
                expected.equals(role) || ("platform-super-admin".equals(expected) && "ROLE_PLATFORM_SUPER_ADMIN".equals(role))
                        || ("institution-operator".equals(expected) && "ROLE_INSTITUTION_OPERATOR".equals(role)));
    }

    private static boolean hasMfa(Authentication authentication) {
        String assurance = String.valueOf(authentication.getAttributes().getOrDefault("mfa_assurance", ""));
        return "recent".equalsIgnoreCase(assurance) || "MFA_RECENT".equalsIgnoreCase(assurance);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
