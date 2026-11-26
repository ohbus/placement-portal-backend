package com.subhrodip.placementportal.access;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import com.subhrodip.placementportal.errors.GovernedException;
import io.micronaut.security.authentication.Authentication;

import java.util.Objects;
import java.util.UUID;

final class ReplayAuthorization {
    private final AuthorizationService.Principal principal;
    private final String reason;
    private final UUID correlationId;
    private final String traceparent;

    ReplayAuthorization(Authentication authentication, AuthorizationService authorizationService,
                        String reason, UUID correlationId, String traceparent) {
        Objects.requireNonNull(authentication, "authentication");
        Objects.requireNonNull(authorizationService, "authorizationService");
        this.principal = authorizationService.principal(authentication);
        this.reason = reason;
        this.correlationId = correlationId;
        this.traceparent = traceparent;
    }

    public String actorId() {
        return principal.subject();
    }

    public String reason() {
        return reason;
    }

    public String issuer() {
        return principal.issuer();
    }

    public String subject() {
        return principal.subject();
    }

    public UUID correlationId() {
        return correlationId;
    }

    public String traceparent() {
        return traceparent;
    }

    public void requireAuthorized() {
        if (principal.subject() == null || principal.subject().isBlank()) {
            throw new GovernedException(ErrorCatalog.ACCESS_DENIED);
        }
        if (!principal.superAdmin() || !principal.mfaRecent()) {
            throw new GovernedException(ErrorCatalog.MFA_REQUIRED);
        }
        if (reason == null || reason.isBlank()) {
            throw new GovernedException(ErrorCatalog.REASON_REQUIRED);
        }
    }

    public void requireAuditable() {
        requireAuthorized();
        if (principal.issuer() == null || principal.issuer().isBlank()
                || principal.subject() == null || principal.subject().isBlank() || correlationId == null) {
            throw new GovernedException(ErrorCatalog.ACCESS_DENIED);
        }
        if ((traceparent != null && !traceparent.matches("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$"))
                || principal.subject().length() > 500 || reason.length() > 500
                || principal.issuer().length() > 500) {
            throw new GovernedException(ErrorCatalog.ACCESS_DENIED);
        }
    }
}
