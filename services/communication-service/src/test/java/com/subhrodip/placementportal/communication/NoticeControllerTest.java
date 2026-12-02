package com.subhrodip.placementportal.communication;

import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class NoticeControllerTest {
    private static final UUID INSTITUTION = UUID.randomUUID();
    private static final Authentication OPERATOR = Authentication.build("operator", List.of("ROLE_OPERATOR"),
            Map.of("institution_id", INSTITUTION.toString()));

    @Test
    void publishesReadsReplaysAndMapsProblems() {
        InMemoryNoticeRepository repository = new InMemoryNoticeRepository();
        NoticeController controller = new NoticeController(new NoticeService(repository, new DirectAudienceResolver(),
                new RecordingAdapter(0), new RecordingAdapter(0)));
        NoticeCommand command = new NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "Synthetic",
                List.of(new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu")));
        UUID correlation = UUID.randomUUID();
        HttpResponse<?> created = controller.publish(OPERATOR, "controller-key", correlation.toString(), "test", "MFA_RECENT", command);
        UUID noticeId = ((NoticeView) created.body()).noticeId();
        assertEquals(HttpStatus.CREATED, created.getStatus());
        assertEquals(HttpStatus.OK, controller.find(OPERATOR, noticeId, INSTITUTION, "read", "MFA_RECENT").getStatus());
        assertEquals(HttpStatus.OK, controller.replay(OPERATOR, noticeId, INSTITUTION, "replay", "MFA_RECENT").getStatus());
        assertEquals(HttpStatus.OK, controller.replay(OPERATOR, noticeId, INSTITUTION, "controller-replay-key",
                "replay", "MFA_RECENT").getStatus());
        assertEquals(HttpStatus.FORBIDDEN, controller.find(OPERATOR, noticeId, UUID.randomUUID(), "read", "MFA_RECENT").getStatus());

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.publish(OPERATOR, "bad", correlation.toString(), "test",
                "MFA_RECENT", new NoticeCommand(INSTITUTION, "welcome", 1, "students", "", "body",
                        command.recipients())).getStatus());
        assertEquals(HttpStatus.CONFLICT, controller.publish(OPERATOR, "controller-key", correlation.toString(), "test",
                "MFA_RECENT", new NoticeCommand(INSTITUTION, "welcome", 2, "students", "Welcome", "Synthetic",
                        command.recipients())).getStatus());
        assertEquals(HttpStatus.CREATED, controller.publish(OPERATOR, "trace-key", correlation.toString(),
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", "test", "MFA_RECENT", command).getStatus());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, controller.publish(OPERATOR, "bad-trace", correlation.toString(),
                "invalid", "test", "MFA_RECENT", command).getStatus());
    }

    @Test
    void unknownNoticesReturnNotFoundForReadAndReplay() {
        NoticeController controller = new NoticeController(new NoticeService(new InMemoryNoticeRepository(),
                new DirectAudienceResolver(), new RecordingAdapter(0), new RecordingAdapter(0)));
        UUID missing = UUID.randomUUID();
        assertEquals(HttpStatus.NOT_FOUND,
                controller.find(OPERATOR, missing, INSTITUTION, "read", "MFA_RECENT").getStatus());
        assertEquals(HttpStatus.NOT_FOUND,
                controller.replay(OPERATOR, missing, INSTITUTION, "replay", "MFA_RECENT").getStatus());
    }

    @Test
    void searchesBoundedInstitutionAuditWithoutSensitiveFields() {
        InMemoryNoticeRepository repository = new InMemoryNoticeRepository();
        NoticeController controller = new NoticeController(new NoticeService(repository, new DirectAudienceResolver(),
                new RecordingAdapter(0), new RecordingAdapter(0)));
        NoticeCommand command = new NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "Synthetic",
                List.of(new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu")));
        UUID correlation = UUID.randomUUID();
        UUID noticeId = ((NoticeView) controller.publish(OPERATOR, "audit-key", correlation.toString(), "publish",
                "MFA_RECENT", command).body()).noticeId();

        HttpResponse<?> response = controller.searchAudit(OPERATOR, INSTITUTION, correlation.toString(), null,
                "search", "MFA_RECENT", 2, 0);
        assertEquals(HttpStatus.OK, response.getStatus());
        @SuppressWarnings("unchecked")
        List<DeliveryAuditView> entries = (List<DeliveryAuditView>) response.body();
        assertEquals(2, entries.size());
        assertEquals(noticeId, entries.getLast().noticeId());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY,
                controller.searchAudit(OPERATOR, INSTITUTION, "bad", null, "search", "MFA_RECENT", 2, 0)
                        .getStatus());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY,
                controller.searchAudit(OPERATOR, INSTITUTION, correlation.toString(), null,
                        "search", "MFA_RECENT", 0, 0).getStatus());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY,
                controller.searchAudit(OPERATOR, INSTITUTION, correlation.toString(), null,
                        "search", "MFA_RECENT", 101, 0).getStatus());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY,
                controller.searchAudit(OPERATOR, INSTITUTION, correlation.toString(), null,
                        "search", "MFA_RECENT", 2, -1).getStatus());
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY,
                controller.searchAudit(OPERATOR, INSTITUTION, " ", null,
                        "search", "MFA_RECENT", 2, 0).getStatus());
        assertEquals(HttpStatus.FORBIDDEN,
                controller.searchAudit(OPERATOR, UUID.randomUUID(), correlation.toString(), null,
                        "search", "MFA_RECENT", 2, 0).getStatus());
    }

    @Test
    void healthIsUp() {
        assertEquals("UP", new HealthController().health().get("status"));
    }

    @Test
    void everyNoticeErrorHasAProblemMapping() throws Exception {
        Method method = NoticeController.class.getDeclaredMethod("problem", NoticeException.Code.class);
        method.setAccessible(true);
        for (NoticeException.Code code : NoticeException.Code.values()) {
            @SuppressWarnings("unchecked")
            HttpResponse<?> response = (HttpResponse<?>) method.invoke(null, code);
            HttpStatus expected = switch (code) {
                case FORBIDDEN -> HttpStatus.FORBIDDEN;
                case NOT_FOUND -> HttpStatus.NOT_FOUND;
                case IDEMPOTENCY_CONFLICT -> HttpStatus.CONFLICT;
                case STORAGE_UNAVAILABLE, ADAPTER_UNAVAILABLE, RETRY_EXHAUSTED -> HttpStatus.SERVICE_UNAVAILABLE;
                case INVALID_REQUEST -> HttpStatus.UNPROCESSABLE_ENTITY;
            };
            assertEquals(expected, response.getStatus());
            assertEquals(Map.of("type", "https://errors.placementportal.local/communication/"
                            + code.name().toLowerCase(), "title", code.name(), "status", expected.getCode()),
                    response.body());
        }
    }
}
