package com.subhrodip.placementportal.communication;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.ArrayList;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class NoticeValidatorTest {
    private static final UUID INSTITUTION = UUID.randomUUID();

    @Test
    void acceptsValidEmailAndSmsAndProducesStableBoundedFingerprint() {
        NoticeCommand command = command(new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"),
                new RecipientCommand("student2", NoticeChannel.SMS, "+919876543210"));
        NoticeValidator.validate("key", UUID.randomUUID().toString(), command);
        assertEquals(64, NoticeValidator.fingerprint(command).length());
        assertEquals(NoticeValidator.fingerprint(command), NoticeValidator.fingerprint(command));
    }

    @Test
    void rejectsMissingFieldsBadDestinationsAndDuplicates() {
        NoticeCommand valid = command(new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"));
        assertInvalid(null, UUID.randomUUID().toString(), valid);
        assertInvalid("key", null, valid);
        assertInvalid("key", UUID.randomUUID().toString(), null);
        assertInvalid("key", UUID.randomUUID().toString(), command(new RecipientCommand("student", NoticeChannel.EMAIL,
                "not-an-email")));
        assertInvalid("key", UUID.randomUUID().toString(), command(new RecipientCommand("student", NoticeChannel.SMS,
                "+00012345678")));
        assertInvalid("key", UUID.randomUUID().toString(), command(new RecipientCommand("student", NoticeChannel.EMAIL,
                "student@example.edu"), new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu")));
        assertNotEquals(NoticeValidator.fingerprint(valid), NoticeValidator.fingerprint(
                new NoticeCommand(INSTITUTION, "welcome", 2, "students", "Welcome", "Synthetic notice", valid.recipients())));
    }

    @Test
    void exercisesEveryValidationBoundary() {
        String correlation = UUID.randomUUID().toString();
        NoticeCommand valid = command(new RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"));
        assertInvalid(" ", correlation, valid);
        assertInvalid("x".repeat(129), correlation, valid);
        assertInvalid("key", " ", valid);
        assertInvalid("key", correlation, new NoticeCommand(null, "welcome", 1, "students", "Welcome", "body",
                valid.recipients()));
        assertInvalid("key", correlation, new NoticeCommand(INSTITUTION, " ", 1, "students", "Welcome", "body",
                valid.recipients()));
        assertInvalid("key", correlation, new NoticeCommand(INSTITUTION, "welcome", 0, "students", "Welcome", "body",
                valid.recipients()));
        assertInvalid("key", correlation, new NoticeCommand(INSTITUTION, "welcome", 1, " ", "Welcome", "body",
                valid.recipients()));
        assertInvalid("key", correlation, new NoticeCommand(INSTITUTION, "welcome", 1, "students", " ", "body",
                valid.recipients()));
        assertInvalid("key", correlation, new NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", " ",
                valid.recipients()));
        assertInvalid("key", correlation, new NoticeCommand(INSTITUTION, "welcome", 1, "students", "x".repeat(241),
                "body", valid.recipients()));
        assertInvalid("key", correlation, new NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome",
                "x".repeat(100_001), valid.recipients()));
        assertInvalid("key", correlation, new NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "body",
                null));
        assertInvalid("key", correlation, new NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "body",
                List.of()));
        List<RecipientCommand> tooMany = new ArrayList<>();
        for (int i = 0; i < 10_001; i++) {
            tooMany.add(new RecipientCommand("student-" + i, NoticeChannel.EMAIL, "student" + i + "@example.edu"));
        }
        assertInvalid("key", correlation, new NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "body",
                tooMany));
        List<RecipientCommand> nullRecipient = new ArrayList<>();
        nullRecipient.add(null);
        assertInvalid("key", correlation, new NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "body",
                nullRecipient));
        assertInvalid("key", correlation, command(new RecipientCommand(" ", NoticeChannel.EMAIL, "student@example.edu")));
        assertInvalid("key", correlation, command(new RecipientCommand("student", null, "student@example.edu")));
        assertInvalid("key", correlation, command(new RecipientCommand("student", NoticeChannel.EMAIL, " ")));
        assertInvalid("key", correlation, command(new RecipientCommand("student", NoticeChannel.EMAIL, "x".repeat(321))));
    }

    private static void assertInvalid(String key, String correlation, NoticeCommand command) {
        assertEquals(NoticeException.Code.INVALID_REQUEST,
                assertThrows(NoticeException.class, () -> NoticeValidator.validate(key, correlation, command)).code());
    }

    private static NoticeCommand command(RecipientCommand... recipients) {
        return new NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "Synthetic notice",
                List.of(recipients));
    }
}
