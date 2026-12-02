package com.subhrodip.placementportal.admin;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.context.annotation.Value;
import jakarta.inject.Inject;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;

import java.util.Map;
import java.util.Locale;
import java.util.UUID;

@Controller("/api/v1/admin/control-plane")
@Secured(SecurityRule.IS_AUTHENTICATED)
public final class AdminControlPlaneController {
    private final AdminAuthorization authorization;
    private final String kafkaStatus;

    public AdminControlPlaneController(AdminAuthorization authorization) {
        this(authorization, "UNKNOWN");
    }

    @Inject
    AdminControlPlaneController(AdminAuthorization authorization,
                                @Value("${KAFKA_STATUS:UNKNOWN}") String kafkaStatus) {
        this.authorization = authorization;
        this.kafkaStatus = normalizeKafkaStatus(kafkaStatus);
    }

    @Get("/scope")
    public HttpResponse<Map<String, String>> scope(HttpRequest<?> request, Authentication authentication,
                                                    @QueryValue("institutionId") UUID institutionId) {
        String scope = authorization.visibleScope(authentication, institutionId);
        return "DENIED".equals(scope) ? HttpResponse.status(HttpStatus.FORBIDDEN)
                : HttpResponse.ok(Map.of("scope", scope));
    }

    @Get("/idp")
    public HttpResponse<Map<String, String>> idp(HttpRequest<?> request, Authentication authentication) {
        return read(authentication, request, Map.of("issuer", "${KEYCLOAK_ISSUER}", "status", "configured"));
    }

    @Get("/health")
    public HttpResponse<Map<String, String>> health(HttpRequest<?> request, Authentication authentication) {
        return read(authentication, request, Map.of("status", "UP", "source", "local-control-plane"));
    }

    @Get("/kafka")
    public HttpResponse<Map<String, String>> kafka(HttpRequest<?> request, Authentication authentication) {
        String dlq = switch (kafkaStatus) {
            case "UP" -> "READY";
            case "DOWN" -> "UNAVAILABLE";
            default -> "operator-check-required";
        };
        return read(authentication, request, Map.of("status", kafkaStatus, "dlq", dlq));
    }

    @Get("/kpis")
    public HttpResponse<Map<String, String>> kpis(HttpRequest<?> request, Authentication authentication) {
        return read(authentication, request, Map.of("status", "STALE", "scope", "visible-institution"));
    }

    @Get("/dashboards")
    public HttpResponse<Map<String, String>> dashboards(HttpRequest<?> request, Authentication authentication) {
        return read(authentication, request, Map.of("grafanaPath", "/grafana", "scope", "visible-institution"));
    }


    private HttpResponse<Map<String, String>> read(Authentication authentication, HttpRequest<?> request,
                                                    Map<String, String> body) {
        String reason = request.getHeaders().get("X-Access-Reason");
        return authorization.canRead(authentication, null, reason) ? HttpResponse.ok(body)
                : HttpResponse.status(HttpStatus.FORBIDDEN);
    }

    private static String normalizeKafkaStatus(String status) {
        String normalized = status == null ? "UNKNOWN" : status.trim().toUpperCase(Locale.ROOT);
        return normalized.equals("UP") || normalized.equals("DOWN") ? normalized : "UNKNOWN";
    }
}
