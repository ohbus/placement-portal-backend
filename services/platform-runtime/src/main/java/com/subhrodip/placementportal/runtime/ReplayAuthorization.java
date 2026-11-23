package com.subhrodip.placementportal.runtime;

public record ReplayAuthorization(String actorId, boolean platformSuperAdmin, boolean mfaRecent, String reason) {
    public void requireAuthorized() {
        if (actorId == null || actorId.isBlank() || !platformSuperAdmin || !mfaRecent || reason == null || reason.isBlank()) {
            throw new SecurityException("DLQ replay requires platform super-admin MFA and reason");
        }
    }
}
