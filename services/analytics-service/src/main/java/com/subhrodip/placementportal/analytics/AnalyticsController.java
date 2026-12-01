package com.subhrodip.placementportal.analytics;

import io.micronaut.context.annotation.Value;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.http.annotation.Post;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Controller("/api/v1/analytics")
@Secured(SecurityRule.IS_AUTHENTICATED)
public final class AnalyticsController {
    private final AnalyticsProjectionService service;

    private final String issuer;
    private final String audience;
    private final String mfaSource;

    public AnalyticsController(AnalyticsProjectionService service,
            @Value("${micronaut.security.token.jwt.claims-validators.issuer:}") String issuer,
            @Value("${micronaut.security.token.jwt.claims-validators.audience:}") String audience,
            @Value("${placementportal.security.mfa-assurance-source:}") String mfaSource) {
        this.service = service;
        this.issuer = issuer;
        this.audience = audience;
        this.mfaSource = mfaSource;
    }

    @Post("/events")
    public HttpResponse<AnalyticsProjectionService.ProjectionResult> ingest(@Body ProjectionEvent event,
                                                                              Authentication authentication,
                                                                              @Header("X-Access-Reason") String reason) {
        AnalyticsScope scope = scope(authentication, reason);
        return HttpResponse.<AnalyticsProjectionService.ProjectionResult>accepted().body(service.accept(event, scope));
    }

    @Post("/rebuild")
    public HttpResponse<Map<String, String>> rebuild(@Body RebuildCommand command,
                                                     Authentication authentication,
                                                     @Header("X-Access-Reason") String reason) {
        AnalyticsScope scope = scope(authentication, reason);
        service.rebuild(command.institutionId(), scope, command.history());
        return HttpResponse.<Map<String, String>>accepted().body(Map.of("status", "REBUILT"));
    }

    @Post("/replay")
    public HttpResponse<AnalyticsProjectionService.ProjectionResult> replay(@Body ProjectionEvent event,
                                                                              Authentication authentication,
                                                                              @Header("X-Access-Reason") String reason) {
        AnalyticsScope scope = scope(authentication, reason);
        return HttpResponse.<AnalyticsProjectionService.ProjectionResult>accepted().body(service.replay(event, scope));
    }

    @Get("/kpis/{kpiId}/{institutionId}")
    public KpiSnapshot query(@PathVariable String kpiId, @PathVariable UUID institutionId,
                             Authentication authentication, @Header("X-Access-Reason") String reason) {
        return service.query(kpiId, institutionId, scope(authentication, reason));
    }

    private AnalyticsScope scope(Authentication authentication, String reason) {
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()) {
            throw new AnalyticsException("authentication required");
        }
        Map<String, Object> attributes = authentication.getAttributes();
        UUID institutionId = parseUuid(attributes.get("institution_id"));
        Set<String> roles = authentication.getRoles() == null
                ? Set.of() : Set.copyOf(authentication.getRoles());
        boolean global = roles.contains("platform-super-admin") || roles.contains("provider-super-admin");
        String issuer = text(attributes.get("iss"));
        String assurance = text(attributes.get("mfa_assurance"));
        String assuranceSource = text(attributes.get("mfa_assurance_source"));
        Object tokenAudience = attributes.get("aud");
        boolean audienceMatches = audience != null && !audience.isBlank()
                && (audience.equals(tokenAudience)
                || tokenAudience instanceof Iterable<?> values && containsAudience(values));
        if (this.issuer == null || this.issuer.isBlank() || !this.issuer.equals(issuer)
                || !audienceMatches || mfaSource == null || mfaSource.isBlank()
                || !mfaSource.equals(assuranceSource)) {
            throw new AnalyticsException("untrusted authorization claims");
        }
        return new AnalyticsScope(issuer, authentication.getName(), institutionId, global,
                assurance, assuranceSource, reason, roles);
    }

    private boolean containsAudience(Iterable<?> values) {
        for (Object value : values) {
            if (audience.equals(value)) {
                return true;
            }
        }
        return false;
    }

    private static UUID parseUuid(Object raw) {
        if (raw instanceof UUID uuid) {
            return uuid;
        }
        try {
            return raw == null ? null : UUID.fromString(raw.toString());
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static String text(Object raw) {
        return raw == null ? "" : raw.toString();
    }

    public record RebuildCommand(UUID institutionId, List<ProjectionEvent> history) {
    }
}
