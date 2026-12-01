package com.subhrodip.placementportal.analytics;

import java.util.Set;
import java.util.UUID;

public record AnalyticsScope(
        String issuer,
        String subject,
        UUID institutionId,
        boolean globalProvider,
        String mfaAssurance,
        String mfaAssuranceSource,
        String reason,
        Set<String> roles) {

    public AnalyticsScope(String subject, UUID institutionId, boolean globalProvider,
                          String mfaAssurance, String reason) {
        this("", subject, institutionId, globalProvider, mfaAssurance, "", reason, Set.of());
    }

    public boolean permits(UUID targetInstitution) {
        if (targetInstitution == null || !trustedClaims()) {
            return false;
        }
        if (!globalProvider) {
            return institutionId != null && institutionId.equals(targetInstitution);
        }
        return permitsGlobal();
    }

    public boolean permitsGlobal() {
        return globalProvider && trustedClaims()
                && roles != null && roles.stream().anyMatch(AnalyticsScope::providerRole)
                && reason != null && !reason.isBlank();
    }

    private boolean trustedClaims() {
        return subject != null && !subject.isBlank()
                && issuer != null && !issuer.isBlank()
                && "MFA_RECENT".equals(mfaAssurance)
                && mfaAssuranceSource != null && !mfaAssuranceSource.isBlank();
    }

    private static boolean providerRole(String role) {
        return "platform-super-admin".equals(role) || "provider-super-admin".equals(role);
    }
}
