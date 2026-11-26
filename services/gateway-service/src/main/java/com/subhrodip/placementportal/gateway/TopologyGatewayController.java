package com.subhrodip.placementportal.gateway;

import com.subhrodip.placementportal.errors.ErrorCatalog;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

import io.micronaut.core.annotation.Nullable;
import java.util.UUID;

@Controller("/api/v1/topology")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
public final class TopologyGatewayController {
    private final PlatformAccessClient platformAccessClient;

    public TopologyGatewayController(PlatformAccessClient platformAccessClient) {
        this.platformAccessClient = platformAccessClient;
    }

    @Get("/institutions")
    public HttpResponse<?> listInstitutions(
            HttpRequest<?> request,
            @QueryValue("limit") @Nullable Integer limit,
            @QueryValue("cursor") @Nullable String cursor) {
        HttpResponse<?> validation = invalidLimit(request, limit);
        if (validation != null) {
            return validation;
        }
        return platformAccessClient.listInstitutions(
                request.getHeaders().get("Authorization"),
                request.getHeaders().get("X-Correlation-Id"),
                request.getHeaders().get("traceparent"),
                request.getHeaders().get("X-Access-Reason"),
                limit,
                cursor);
    }

    @Post("/institutions")
    public HttpResponse<?> createInstitution(
            HttpRequest<?> request,
            @Header("Idempotency-Key") String idempotencyKey,
            @Body InstitutionCommand command) {
        if (command == null) {
            return malformedRequest(request);
        }
        return platformAccessClient.createInstitution(
                request.getHeaders().get("Authorization"),
                idempotencyKey,
                request.getHeaders().get("X-Correlation-Id"),
                request.getHeaders().get("traceparent"),
                command.reason(),
                command);
    }

    @Get("/campuses")
    public HttpResponse<?> listCampuses(HttpRequest<?> request, @QueryValue @Nullable UUID institutionId,
                                                  @QueryValue @Nullable Integer limit, @QueryValue @Nullable String cursor) {
        HttpResponse<?> validation = invalidTenantCollection(request, institutionId, limit);
        if (validation != null) {
            return validation;
        }
        return platformAccessClient.listCampuses(request.getHeaders().get("Authorization"),
                request.getHeaders().get("X-Correlation-Id"), request.getHeaders().get("traceparent"),
                request.getHeaders().get("X-Access-Reason"), institutionId, limit, cursor);
    }

    @Post("/campuses")
    public HttpResponse<?> createCampus(HttpRequest<?> request, @Header("Idempotency-Key") String idempotencyKey,
                                             @Body CampusCommand command) {
        if (command == null) {
            return malformedRequest(request);
        }
        return platformAccessClient.createCampus(request.getHeaders().get("Authorization"), idempotencyKey,
                request.getHeaders().get("X-Correlation-Id"), request.getHeaders().get("traceparent"), command);
    }

    @Get("/departments")
    public HttpResponse<?> listDepartments(HttpRequest<?> request, @QueryValue @Nullable UUID institutionId,
                                                        @QueryValue @Nullable Integer limit, @QueryValue @Nullable String cursor) {
        HttpResponse<?> validation = invalidTenantCollection(request, institutionId, limit);
        if (validation != null) {
            return validation;
        }
        return platformAccessClient.listDepartments(request.getHeaders().get("Authorization"),
                request.getHeaders().get("X-Correlation-Id"), request.getHeaders().get("traceparent"),
                request.getHeaders().get("X-Access-Reason"), institutionId, limit, cursor);
    }

    @Post("/departments")
    public HttpResponse<?> createDepartment(HttpRequest<?> request, @Header("Idempotency-Key") String idempotencyKey,
                                                     @Body DepartmentCommand command) {
        if (command == null) {
            return malformedRequest(request);
        }
        return platformAccessClient.createDepartment(request.getHeaders().get("Authorization"), idempotencyKey,
                request.getHeaders().get("X-Correlation-Id"), request.getHeaders().get("traceparent"), command);
    }

    @Get("/relationships")
    public HttpResponse<?> listRelationships(HttpRequest<?> request, @QueryValue @Nullable UUID institutionId,
                                                             @QueryValue @Nullable Integer limit, @QueryValue @Nullable String cursor) {
        HttpResponse<?> validation = invalidTenantCollection(request, institutionId, limit);
        if (validation != null) {
            return validation;
        }
        return platformAccessClient.listRelationships(request.getHeaders().get("Authorization"),
                request.getHeaders().get("X-Correlation-Id"), request.getHeaders().get("traceparent"),
                request.getHeaders().get("X-Access-Reason"), institutionId, limit, cursor);
    }

    private static HttpResponse<?> invalidTenantCollection(HttpRequest<?> request, UUID institutionId, Integer limit) {
        if (institutionId == null) {
            return ProblemResponses.of(ErrorCatalog.TENANT_CONTEXT_REQUIRED,
                    request.getHeaders().get("X-Correlation-Id"));
        }
        return invalidLimit(request, limit);
    }

    private static HttpResponse<?> invalidLimit(HttpRequest<?> request, Integer limit) {
        if (limit != null && (limit < 1 || limit > 100)) {
            return ProblemResponses.of(ErrorCatalog.PAGINATION_INVALID,
                    request.getHeaders().get("X-Correlation-Id"));
        }
        return null;
    }

    private static HttpResponse<?> malformedRequest(HttpRequest<?> request) {
        return ProblemResponses.of(ErrorCatalog.MALFORMED_REQUEST,
                request.getHeaders().get("X-Correlation-Id"));
    }

    @Post("/relationships")
    public HttpResponse<?> createRelationship(HttpRequest<?> request, @Header("Idempotency-Key") String idempotencyKey,
                                                         @Body RelationshipCommand command) {
        if (command == null) {
            return malformedRequest(request);
        }
        return platformAccessClient.createRelationship(request.getHeaders().get("Authorization"), idempotencyKey,
                request.getHeaders().get("X-Correlation-Id"), request.getHeaders().get("traceparent"), command);
    }
}
