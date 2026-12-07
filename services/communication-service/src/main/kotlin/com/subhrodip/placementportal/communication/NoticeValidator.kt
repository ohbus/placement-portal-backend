package com.subhrodip.placementportal.communication

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale
import java.util.UUID

object NoticeValidator {
    private const val MAX_BODY = 100_000

    @JvmStatic fun validate(idempotencyKey: String?, correlationId: String?, command: NoticeCommand?) {
        if (idempotencyKey.isNullOrBlank() || idempotencyKey.length > 128 || command == null ||
            command.institutionId == null || command.templateName.isNullOrBlank() || command.templateVersion <= 0 ||
            command.audience.isNullOrBlank() || command.subject.isNullOrBlank() || command.body.isNullOrBlank() ||
            command.subject.length > 240 || command.body.length > MAX_BODY || command.recipients.isNullOrEmpty() || command.recipients.size > 10_000
        ) throw NoticeException(NoticeException.Code.INVALID_REQUEST)
        parseCorrelationId(correlationId)
        val keys = mutableSetOf<String>()
        command.recipients.forEach { recipient ->
            if (recipient == null || recipient.destination.isNullOrBlank() || recipient.channel == null || recipient.subjectReference.isNullOrBlank() ||
                recipient.destination.length > 320 || !validDestination(recipient) ||
                !keys.add("${recipient.subjectReference}|${recipient.channel}|${recipient.destination.lowercase(Locale.ROOT)}")) {
                throw NoticeException(NoticeException.Code.INVALID_REQUEST)
            }
        }
    }

    @JvmStatic fun parseCorrelationId(correlationId: String?): UUID {
        if (correlationId.isNullOrBlank()) throw NoticeException(NoticeException.Code.INVALID_REQUEST)
        return try {
            UUID.fromString(correlationId)
        } catch (exception: IllegalArgumentException) {
            throw NoticeException(NoticeException.Code.INVALID_REQUEST, exception)
        }
    }

    @JvmStatic fun validateTraceparent(value: String?) {
        if (!value.isNullOrBlank() && !traceparent.matches(value)) throw NoticeException(NoticeException.Code.INVALID_REQUEST)
    }

    @JvmStatic fun fingerprint(command: NoticeCommand): String = HexFormat.of().formatHex(
        MessageDigest.getInstance("SHA-256").digest(
            ("${command.institutionId}|${command.templateName}|${command.templateVersion}|${command.audience}|" +
                "${command.subject}|${command.body}|${command.recipients}").toByteArray(StandardCharsets.UTF_8),
        ),
    )

    private fun validDestination(recipient: RecipientCommand): Boolean = when (recipient.channel) {
        NoticeChannel.EMAIL -> email.matches(recipient.destination!!)
        NoticeChannel.SMS -> phone.matches(recipient.destination!!)
        null -> false
    }

    private val traceparent = Regex("^00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}$")
    private val email = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")
    private val phone = Regex("^\\+?[1-9][0-9]{7,14}$")
}
