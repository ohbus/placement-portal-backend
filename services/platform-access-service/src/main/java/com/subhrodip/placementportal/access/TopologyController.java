package com.subhrodip.placementportal.access;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

import java.util.UUID;
import java.util.function.Function;

@Controller("/api/v1/topology")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
public final class TopologyController {
    private final TopologyService service;

    public TopologyController(TopologyService service) {
        this.service = service;
    }

    @Get("/campuses")
    public HttpResponse<?> listCampuses(Authentication authentication, @QueryValue UUID institutionId,
                                        @QueryValue(defaultValue = "25") int limit,
                                        @QueryValue @Nullable String cursor, @Header("X-Access-Reason") @Nullable String reason,
                                        @Header("X-Correlation-Id") String correlationId,
                                        @Header("traceparent") @Nullable String traceparent) {
        PlatformContextValidator.Validation context = PlatformContextValidator.validate(correlationId, traceparent);
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context);
        }
        return safe(authentication, "topology.campus.list", institutionId, reason, traceparent, context.correlationId(),
                () -> service.listCampuses(authentication, institutionId, limit, cursor, reason,
                        context.correlationId(), traceparent));
    }

    @Post("/campuses")
    public HttpResponse<?> createCampus(Authentication authentication, @Body CampusCommand command,
                                        @Header("Idempotency-Key") String idempotencyKey,
                                        @Header("X-Correlation-Id") String correlationId,
                                        @Header("traceparent") String traceparent) {
        PlatformContextValidator.Validation context = PlatformContextValidator.validate(correlationId, traceparent);
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context);
        }
        if (command == null || !TopologyCommandBoundary.hasRecentMfa(command.mfaAssurance())) {
            return TopologyCommandBoundary.invalidMfa(context.correlationId());
        }
        return safe(authentication, "topology.campus.create", command == null ? null : command.institutionId(),
                command == null ? null : command.reason(), traceparent, context.correlationId(),
                () -> service.createCampus(authentication, command, idempotencyKey,
                        context.correlationId(), traceparent),
                value -> HttpResponse.created(((TopologyService.CreateCampusResult) value).campus()));
    }

    @Get("/departments")
    public HttpResponse<?> listDepartments(Authentication authentication, @QueryValue UUID institutionId,
                                           @QueryValue(defaultValue = "25") int limit,
                                           @QueryValue @Nullable String cursor, @Header("X-Access-Reason") @Nullable String reason,
                                           @Header("X-Correlation-Id") String correlationId,
                                           @Header("traceparent") @Nullable String traceparent) {
        PlatformContextValidator.Validation context = PlatformContextValidator.validate(correlationId, traceparent);
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context);
        }
        return safe(authentication, "topology.department.list", institutionId, reason, traceparent, context.correlationId(),
                () -> service.listDepartments(authentication, institutionId, limit, cursor, reason,
                        context.correlationId(), traceparent));
    }

    @Post("/departments")
    public HttpResponse<?> createDepartment(Authentication authentication, @Body DepartmentCommand command,
                                             @Header("Idempotency-Key") String idempotencyKey,
                                             @Header("X-Correlation-Id") String correlationId,
                                             @Header("traceparent") String traceparent) {
        PlatformContextValidator.Validation context = PlatformContextValidator.validate(correlationId, traceparent);
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context);
        }
        if (command == null || !TopologyCommandBoundary.hasRecentMfa(command.mfaAssurance())) {
            return TopologyCommandBoundary.invalidMfa(context.correlationId());
        }
        return safe(authentication, "topology.department.create", command == null ? null : command.institutionId(),
                command == null ? null : command.reason(), traceparent, context.correlationId(),
                () -> service.createDepartment(authentication, command, idempotencyKey,
                        context.correlationId(), traceparent),
                value -> HttpResponse.created(((TopologyService.CreateDepartmentResult) value).department()));
    }

    @Get("/relationships")
    public HttpResponse<?> listRelationships(Authentication authentication, @QueryValue UUID institutionId,
                                             @QueryValue(defaultValue = "25") int limit,
                                             @QueryValue @Nullable String cursor, @Header("X-Access-Reason") @Nullable String reason,
                                             @Header("X-Correlation-Id") String correlationId,
                                             @Header("traceparent") @Nullable String traceparent) {
        PlatformContextValidator.Validation context = PlatformContextValidator.validate(correlationId, traceparent);
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context);
        }
        return safe(authentication, "topology.relationship.list", institutionId, reason, traceparent, context.correlationId(),
                () -> service.listRelationships(authentication, institutionId, limit, cursor, reason,
                        context.correlationId(), traceparent));
    }

    @Post("/relationships")
    public HttpResponse<?> createRelationship(Authentication authentication, @Body RelationshipCommand command,
                                               @Header("Idempotency-Key") String idempotencyKey,
                                               @Header("X-Correlation-Id") String correlationId,
                                               @Header("traceparent") String traceparent) {
        PlatformContextValidator.Validation context = PlatformContextValidator.validate(correlationId, traceparent);
        if (!context.valid()) {
            return PlatformContextValidator.malformed(context);
        }
        if (command == null || !TopologyCommandBoundary.hasRecentMfa(command.mfaAssurance())) {
            return TopologyCommandBoundary.invalidMfa(context.correlationId());
        }
        return safe(authentication, "topology.relationship.create", command == null ? null : command.institutionId(),
                command == null ? null : command.reason(), traceparent, context.correlationId(),
                () -> service.createRelationship(authentication, command, idempotencyKey,
                        context.correlationId(), traceparent),
                value -> HttpResponse.created(((TopologyService.CreateRelationshipResult) value).relationship()));
    }

    private HttpResponse<?> safe(Authentication authentication, String action, UUID institutionId, String reason,
                                String traceparent, UUID correlationId, Work work) {
        return safe(authentication, action, institutionId, reason, traceparent, correlationId, work, HttpResponse::ok);
    }

    private HttpResponse<?> safe(Authentication authentication, String action, UUID institutionId, String reason,
                                String traceparent, UUID correlationId, Work work,
                                Function<Object, HttpResponse<?>> success) {
        try {
            return success.apply(work.run());
        } catch (AuthorizationService.AccessDeniedException exception) {
            if (exception.error() != PlatformError.INVALID_TOKEN
                    && exception.error() != PlatformError.INVALID_REQUEST) {
                service.recordDenied(authentication, action, institutionId, reason,
                        correlationId, traceparent);
            }
            return HttpResponse.status(exception.error().status())
                    .contentType("application/problem+json")
                    .body(PlatformProblemDetails.of(exception.error(), correlationId));
        } catch (PlatformException exception) {
            return HttpResponse.status(exception.error().status())
                    .contentType("application/problem+json")
                    .body(PlatformProblemDetails.of(exception.error(), correlationId));
        }
    }

    @FunctionalInterface
    private interface Work { Object run(); }
}
