package com.subhrodip.placementportal.assessment;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AssessmentControllerTest {
    private static final UUID INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID EXAMINATION = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID STUDENT = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private final Authentication operator = Authentication.build("operator", List.of("institution-operator"),
            Map.of("institution_id", INSTITUTION.toString(), "mfa_assurance", "MFA_RECENT"));
    private final AssessmentController controller = new AssessmentController(new StubAssessmentService());

    @Test
    void exposesHealthAndDelegatesCommands() {
        assertEquals("UP", new HealthController().health().get("status"));
        UUID result = UUID.fromString("00000000-0000-0000-0000-000000000004");
        assertEquals(result, controller.createScheme(operator,
                new AssessmentSchemeCommand(INSTITUTION, "Final", BigDecimal.ONE, BigDecimal.TEN, "setup"), "key-1234").get("schemeId"));
        assertEquals(result, controller.createExamination(operator,
                new ExaminationCommand(INSTITUTION, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), Instant.now(), "setup"), "key-1235").get("examinationId"));
        assertEquals(result, controller.recordMark(operator,
                new MarkCommand(INSTITUTION, EXAMINATION, STUDENT, BigDecimal.ONE, "entry"), "key-1236").get("markId"));
        assertEquals(result, controller.advanceMark(operator, INSTITUTION, EXAMINATION, STUDENT,
                "REVIEWED", "key-1237", "review").get("markId"));
        assertEquals(result, controller.publish(operator, INSTITUTION, EXAMINATION, STUDENT,
                "key-1238", "publish", null, null).resultId());
        assertEquals(result, controller.transcript(operator, INSTITUTION, STUDENT,
                "key-1239", "download", null, null).transcriptId());
        assertEquals(result, controller.result(operator, INSTITUTION, result, "read").resultId());
        assertEquals(result, controller.correct(operator, INSTITUTION, result,
                new CorrectionCommand(BigDecimal.ONE), "key-1240", "correction", null, null).resultId());
        assertEquals(result, controller.getTranscript(operator, INSTITUTION, result, "download").transcriptId());
        String correlationId = "00000000-0000-0000-0000-000000000030";
        String traceparent = "00-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbb-01";
        assertEquals(result, controller.publish(operator, INSTITUTION, EXAMINATION, STUDENT,
                "key-1241", "publish", correlationId, traceparent).resultId());
        assertEquals(result, controller.transcript(operator, INSTITUTION, STUDENT,
                "key-1242", "download", correlationId, traceparent).transcriptId());
        assertEquals(result, controller.correct(operator, INSTITUTION, result,
                new CorrectionCommand(BigDecimal.ONE), "key-1243", "correction", correlationId,
                traceparent).resultId());
    }

    private static final class StubAssessmentService extends AssessmentService {
        StubAssessmentService() { super(null); }

        @Override public UUID createScheme(Authentication authentication, AssessmentSchemeCommand command, String key) { return UUID.fromString("00000000-0000-0000-0000-000000000004"); }
        @Override public UUID createExamination(Authentication authentication, ExaminationCommand command, String key) { return UUID.fromString("00000000-0000-0000-0000-000000000004"); }
        @Override public UUID recordMark(Authentication authentication, MarkCommand command, String key) { return UUID.fromString("00000000-0000-0000-0000-000000000004"); }
        @Override public UUID advanceMark(Authentication authentication, UUID institutionId, UUID examinationId, UUID studentId, String state, String key, String reason) { return UUID.fromString("00000000-0000-0000-0000-000000000004"); }
        @Override public ResultView publish(Authentication authentication, UUID institutionId, UUID examinationId, UUID studentId, String key, String reason) { return result(); }
        @Override public ResultView publish(Authentication authentication, UUID institutionId, UUID examinationId, UUID studentId, String key, String reason, String correlationId, String traceparent) { return result(); }
        @Override public TranscriptView generateTranscript(Authentication authentication, UUID institutionId, UUID studentId, String key, String reason) { return transcript(); }
        @Override public TranscriptView generateTranscript(Authentication authentication, UUID institutionId, UUID studentId, String key, String reason, String correlationId, String traceparent) { return transcript(); }
        @Override public ResultView getResult(Authentication authentication, UUID institutionId, UUID resultId, String reason) { return result(); }
        @Override public ResultView correctPublished(Authentication authentication, UUID institutionId, UUID resultId, BigDecimal mark, String key, String reason) { return result(); }
        @Override public ResultView correctPublished(Authentication authentication, UUID institutionId, UUID resultId, BigDecimal mark, String key, String reason, String correlationId, String traceparent) { return result(); }
        @Override public TranscriptView getTranscript(Authentication authentication, UUID institutionId, UUID transcriptId, String reason) { return transcript(); }

        private ResultView result() { return new ResultView(UUID.fromString("00000000-0000-0000-0000-000000000004"), INSTITUTION, STUDENT, EXAMINATION, BigDecimal.ONE, "A", BigDecimal.TEN, BigDecimal.TEN, 1, "PUBLISHED"); }
        private TranscriptView transcript() { return new TranscriptView(UUID.fromString("00000000-0000-0000-0000-000000000004"), INSTITUTION, STUDENT, UUID.randomUUID(), "private://transcript", Instant.now().plusSeconds(300)); }
    }
}
