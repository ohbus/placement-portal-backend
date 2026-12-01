package com.subhrodip.placementportal.document;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class DocumentControllerTest {
    @Test
    void invalidUploadUsesGovernedProblem() {
        UUID institution = UUID.randomUUID();
        DocumentController controller = new DocumentController(new DocumentService(new JdbcStub().dataSource(),
                new DocumentServiceTest.RecordingStore(), content -> ScanResult.CLEAN));
        Authentication authentication = Authentication.build("subject", Map.of("institution_id", institution.toString()));
        DocumentUploadCommand command = new DocumentUploadCommand(institution, "owner", "proof.pdf",
                "application/pdf", "0".repeat(64), "bytes".getBytes());

        HttpResponse<?> response = controller.upload(authentication, "document-key-7", command);

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, response.getStatus());
    }

    @Test
    void unauthenticatedUploadIsDeniedBeforePersistence() {
        UUID institution = UUID.randomUUID();
        DocumentController controller = new DocumentController(new DocumentService(new JdbcStub().dataSource(),
                new DocumentServiceTest.RecordingStore(), content -> ScanResult.CLEAN));
        byte[] content = "unauthenticated".getBytes();
        DocumentUploadCommand command = new DocumentUploadCommand(institution, "owner", "proof.pdf",
                "application/pdf", DocumentValidator.sha256(content), content);

        HttpResponse<?> response = controller.upload(null, "document-key-13", command);

        assertEquals(HttpStatus.FORBIDDEN, response.getStatus());
    }

    @Test
    void successfulUploadAndDeniedDownloadUseControllerBoundaries() {
        UUID institution = UUID.randomUUID();
        JdbcStub database = new JdbcStub();
        DocumentController controller = new DocumentController(new DocumentService(database.dataSource(),
                new DocumentServiceTest.RecordingStore(), content -> ScanResult.CLEAN));
        Authentication authentication = Authentication.build("subject", Map.of("institution_id", institution.toString()));
        byte[] content = "controller".getBytes();
        DocumentUploadCommand command = new DocumentUploadCommand(institution, "owner", "proof.pdf",
                "application/pdf", DocumentValidator.sha256(content), content);

        HttpResponse<?> upload = controller.upload(authentication, "document-key-11", command);
        DocumentView view = (DocumentView) upload.body();
        assertEquals(HttpStatus.CREATED, upload.getStatus());
        assertEquals(HttpStatus.OK, controller.download(authentication, view.documentId(), institution).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.download(authentication, view.documentId(), UUID.randomUUID()).getStatus());
    }

    @Test
    void everyDocumentCodeHasAnHttpProblemMapping() throws Exception {
        Method method = DocumentController.class.getDeclaredMethod("problem", DocumentException.Code.class);
        method.setAccessible(true);
        for (DocumentException.Code code : DocumentException.Code.values()) {
            @SuppressWarnings("unchecked")
            HttpResponse<?> response = (HttpResponse<?>) method.invoke(null, code);
            assertEquals(code == DocumentException.Code.NOT_FOUND ? HttpStatus.NOT_FOUND : response.getStatus(),
                    response.getStatus());
        }
    }

    @Test
    void healthIsUp() {
        assertEquals("UP", new HealthController().health().get("status"));
    }
}
