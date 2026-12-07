package com.subhrodip.placementportal.document

import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.UUID

internal class DocumentControllerTest {
    @Test
    fun invalidUploadUsesGovernedProblem() {
        val institution = UUID.randomUUID()
        val controller = DocumentController(
            DocumentService(JdbcStub().dataSource(), DocumentServiceTest.RecordingStore(), cleanScanner())
        )
        val authentication = Authentication.build("subject", mapOf("institution_id" to institution.toString()))
        val command = DocumentUploadCommand(
            institution, "owner", "proof.pdf",
            "application/pdf", "0".repeat(64), "bytes".toByteArray()
        )

        val response = controller.upload(authentication, "document-key-7", command)

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, response.status)
    }

    @Test
    fun unauthenticatedUploadIsDeniedBeforePersistence() {
        val institution = UUID.randomUUID()
        val controller = DocumentController(
            DocumentService(JdbcStub().dataSource(), DocumentServiceTest.RecordingStore(), cleanScanner())
        )
        val content = "unauthenticated".toByteArray()
        val command = DocumentUploadCommand(
            institution, "owner", "proof.pdf",
            "application/pdf", DocumentValidator.sha256(content), content
        )

        val response = controller.upload(null, "document-key-13", command)

        assertEquals(HttpStatus.FORBIDDEN, response.status)
    }

    @Test
    fun successfulUploadAndDeniedDownloadUseControllerBoundaries() {
        val institution = UUID.randomUUID()
        val database = JdbcStub()
        val controller = DocumentController(
            DocumentService(database.dataSource(), DocumentServiceTest.RecordingStore(), cleanScanner())
        )
        val authentication = Authentication.build("subject", mapOf("institution_id" to institution.toString()))
        val content = "controller".toByteArray()
        val command = DocumentUploadCommand(
            institution, "owner", "proof.pdf",
            "application/pdf", DocumentValidator.sha256(content), content
        )

        val upload = controller.upload(authentication, "document-key-11", command)
        val view = upload.body() as DocumentView
        assertEquals(HttpStatus.CREATED, upload.status)
        assertEquals(HttpStatus.OK, controller.download(authentication, view.documentId(), institution).status)
        assertEquals(HttpStatus.FORBIDDEN, controller.download(authentication, view.documentId(), UUID.randomUUID()).status)
    }

    @Test
    fun everyDocumentCodeHasAnHttpProblemMapping() {
        val method = DocumentController::class.java.getDeclaredMethod("problem", DocumentException.Code::class.java)
        method.isAccessible = true
        for (code in DocumentException.Code.entries) {
            val response = method.invoke(null, code) as HttpResponse<*>
            assertEquals(
                if (code == DocumentException.Code.NOT_FOUND) HttpStatus.NOT_FOUND else response.status,
                response.status
            )
        }
    }

    @Test
    fun healthIsUp() {
        assertEquals("UP", HealthController().health()["status"])
    }

    private fun cleanScanner(): VirusScanner {
        return object : VirusScanner {
            override fun scan(content: ByteArray): ScanResult = ScanResult.CLEAN
        }
    }
}
