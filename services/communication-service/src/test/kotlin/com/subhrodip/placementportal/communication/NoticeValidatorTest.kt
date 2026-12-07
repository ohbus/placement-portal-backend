package com.subhrodip.placementportal.communication

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.UUID

internal class NoticeValidatorTest {
    @Test
    fun acceptsValidEmailAndSmsAndProducesStableBoundedFingerprint() {
        val command = command(
            RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"),
            RecipientCommand("student2", NoticeChannel.SMS, "+919876543210")
        )
        NoticeValidator.validate("key", UUID.randomUUID().toString(), command)
        assertEquals(64, NoticeValidator.fingerprint(command).length)
        assertEquals(NoticeValidator.fingerprint(command), NoticeValidator.fingerprint(command))
    }

    @Test
    fun rejectsMissingFieldsBadDestinationsAndDuplicates() {
        val valid = command(RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"))
        assertInvalid(null, UUID.randomUUID().toString(), valid)
        assertInvalid("key", null, valid)
        assertInvalid("key", UUID.randomUUID().toString(), null)
        assertInvalid(
            "key", UUID.randomUUID().toString(),
            command(RecipientCommand("student", NoticeChannel.EMAIL, "not-an-email"))
        )
        assertInvalid(
            "key", UUID.randomUUID().toString(),
            command(RecipientCommand("student", NoticeChannel.SMS, "+00012345678"))
        )
        assertInvalid(
            "key", UUID.randomUUID().toString(),
            command(
                RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"),
                RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu")
            )
        )
        assertNotEquals(
            NoticeValidator.fingerprint(valid),
            NoticeValidator.fingerprint(
                NoticeCommand(INSTITUTION, "welcome", 2, "students", "Welcome", "Synthetic notice", valid.recipients())
            )
        )
    }

    @Test
    fun exercisesEveryValidationBoundary() {
        val correlation = UUID.randomUUID().toString()
        val valid = command(RecipientCommand("student", NoticeChannel.EMAIL, "student@example.edu"))
        assertInvalid(" ", correlation, valid)
        assertInvalid("x".repeat(129), correlation, valid)
        assertInvalid("key", " ", valid)
        assertInvalid("key", "not-a-uuid", valid)
        assertInvalid(
            "key", correlation,
            NoticeCommand(null, "welcome", 1, "students", "Welcome", "body", valid.recipients())
        )
        assertInvalid(
            "key", correlation,
            NoticeCommand(INSTITUTION, " ", 1, "students", "Welcome", "body", valid.recipients())
        )
        assertInvalid(
            "key", correlation,
            NoticeCommand(INSTITUTION, "welcome", 0, "students", "Welcome", "body", valid.recipients())
        )
        assertInvalid(
            "key", correlation,
            NoticeCommand(INSTITUTION, "welcome", 1, " ", "Welcome", "body", valid.recipients())
        )
        assertInvalid(
            "key", correlation,
            NoticeCommand(INSTITUTION, "welcome", 1, "students", " ", "body", valid.recipients())
        )
        assertInvalid(
            "key", correlation,
            NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", " ", valid.recipients())
        )
        assertInvalid(
            "key", correlation,
            NoticeCommand(INSTITUTION, "welcome", 1, "students", "x".repeat(241), "body", valid.recipients())
        )
        assertInvalid(
            "key", correlation,
            NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "x".repeat(100_001), valid.recipients())
        )
        assertInvalid(
            "key", correlation,
            NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "body", null)
        )
        assertInvalid(
            "key", correlation,
            NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "body", emptyList())
        )
        val tooMany = (0 until 10_001).map { i ->
            RecipientCommand("student-$i", NoticeChannel.EMAIL, "student$i@example.edu")
        }
        assertInvalid(
            "key", correlation,
            NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "body", tooMany)
        )
        @Suppress("UNCHECKED_CAST")
        val nullRecipient = listOf<RecipientCommand?>(null) as List<RecipientCommand>
        assertInvalid(
            "key", correlation,
            NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "body", nullRecipient)
        )
        assertInvalid("key", correlation, command(RecipientCommand(" ", NoticeChannel.EMAIL, "student@example.edu")))
        assertInvalid("key", correlation, command(RecipientCommand("student", null, "student@example.edu")))
        assertInvalid("key", correlation, command(RecipientCommand("student", NoticeChannel.EMAIL, " ")))
        assertInvalid("key", correlation, command(RecipientCommand("student", NoticeChannel.EMAIL, "x".repeat(321))))
    }

    private companion object {
        val INSTITUTION: UUID = UUID.randomUUID()

        fun assertInvalid(key: String?, correlation: String?, command: NoticeCommand?) {
            assertEquals(
                NoticeException.Code.INVALID_REQUEST,
                assertThrows(NoticeException::class.java) {
                    NoticeValidator.validate(key, correlation, command)
                }.code()
            )
        }

        fun command(vararg recipients: RecipientCommand): NoticeCommand {
            return NoticeCommand(INSTITUTION, "welcome", 1, "students", "Welcome", "Synthetic notice", recipients.toList())
        }
    }
}
