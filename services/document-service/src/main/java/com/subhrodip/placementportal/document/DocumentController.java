package com.subhrodip.placementportal.document;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.PathVariable;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.security.rules.SecurityRule;

import java.util.Map;
import java.util.UUID;

@Controller("/api/v1/documents")
@Secured(SecurityRule.IS_AUTHENTICATED)
public final class DocumentController {
    private final DocumentService documentService;

    public DocumentController(DocumentService documentService) {
        this.documentService = documentService;
    }

    @Post
    public HttpResponse<?> upload(Authentication authentication,
                                  @Header("Idempotency-Key") String idempotencyKey,
                                  @Body DocumentUploadCommand command) {
        try {
            return HttpResponse.created(documentService.upload(authentication, idempotencyKey, command));
        } catch (DocumentException exception) {
            return problem(exception.code());
        }
    }

    @Get("/{documentId}/download")
    public HttpResponse<?> download(Authentication authentication,
                                    @PathVariable UUID documentId,
                                    @Header("X-Institution-Id") UUID institutionId) {
        try {
            return HttpResponse.ok(documentService.download(authentication, institutionId, documentId));
        } catch (DocumentException exception) {
            return problem(exception.code());
        }
    }

    private static HttpResponse<?> problem(DocumentException.Code code) {
        HttpStatus status = switch (code) {
            case FORBIDDEN, QUARANTINED, EXPIRED -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case IDEMPOTENCY_CONFLICT -> HttpStatus.CONFLICT;
            case STORAGE_UNAVAILABLE, SCAN_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            case INVALID_REQUEST, CHECKSUM_MISMATCH, UNSUPPORTED_TYPE -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        return HttpResponse.status(status).contentType("application/problem+json")
                .body(Map.of("type", "https://errors.placementportal.local/document/" + code.name().toLowerCase(),
                        "title", code.name(), "status", status.getCode()));
    }
}
