package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.GovernedException;

import java.util.UUID;

public record ReplayAuthorization(String actorId, boolean platformSuperAdmin, boolean mfaRecent, String reason,
                                  String issuer, String subject, UUID correlationId, String traceparent) {
    public ReplayAuthorization(String actorId, boolean platformSuperAdmin, boolean mfaRecent, String reason) {
        this(actorId, platformSuperAdmin, mfaRecent, reason, null, null, null, null);
    }

    public void requireAuthorized() {
        if (actorId == null || actorId.isBlank()) {
            throw new GovernedException(ErrorCatalog.ACCESS_DENIED);
        }
        if (!platformSuperAdmin || !mfaRecent) {
            throw new GovernedException(ErrorCatalog.MFA_REQUIRED);
        }
        if (reason == null || reason.isBlank()) {
            throw new GovernedException(ErrorCatalog.REASON_REQUIRED);
        }
    }

    public void requireAuditable() {
        requireAuthorized();
        if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank() || correlationId == null) {
            throw new GovernedException(ErrorCatalog.ACCESS_DENIED);
        }
        if ((traceparent != null && !traceparent.matches("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$"))
                || actorId.length() > 500 || reason.length() > 500 || issuer.length() > 500 || subject.length() > 500) {
            throw new GovernedException(ErrorCatalog.ACCESS_DENIED);
        }
    }
}
