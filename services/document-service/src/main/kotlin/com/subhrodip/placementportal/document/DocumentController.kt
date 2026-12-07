package com.subhrodip.placementportal.document

import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Header
import io.micronaut.http.annotation.PathVariable
import io.micronaut.http.annotation.Post
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.security.annotation.Secured
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.rules.SecurityRule
import java.util.UUID

@Controller("/api/v1/documents")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
class DocumentController(private val documentService: DocumentService) {
    @Post
    fun upload(
        authentication: Authentication?,
        @Header("Idempotency-Key") idempotencyKey: String?,
        @Body command: DocumentUploadCommand?,
    ): HttpResponse<Any> = try {
        HttpResponse.created(documentService.upload(authentication, idempotencyKey, command))
    } catch (exception: DocumentException) {
        problem(exception.code)
    }

    @Get("/{documentId}/download")
    fun download(
        authentication: Authentication?,
        @PathVariable documentId: UUID,
        @Header("X-Institution-Id") institutionId: UUID?,
    ): HttpResponse<Any> = try {
        HttpResponse.ok(documentService.download(authentication, institutionId, documentId))
    } catch (exception: DocumentException) {
        problem(exception.code)
    }

    companion object {
        @JvmStatic
        private fun problem(code: DocumentException.Code): HttpResponse<Any> {
        val status = when (code) {
            DocumentException.Code.FORBIDDEN, DocumentException.Code.QUARANTINED, DocumentException.Code.EXPIRED -> HttpStatus.FORBIDDEN
            DocumentException.Code.NOT_FOUND -> HttpStatus.NOT_FOUND
            DocumentException.Code.IDEMPOTENCY_CONFLICT -> HttpStatus.CONFLICT
            DocumentException.Code.STORAGE_UNAVAILABLE, DocumentException.Code.SCAN_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE
            DocumentException.Code.INVALID_REQUEST, DocumentException.Code.CHECKSUM_MISMATCH -> HttpStatus.UNPROCESSABLE_ENTITY
        }
        return HttpResponse.status<Any>(status).contentType("application/problem+json")
            .body(mapOf("type" to "https://errors.placementportal.local/document/${code.name.lowercase()}", "title" to code.name, "status" to status.code))
        }
    }
}
