package com.subhrodip.placementportal.communication

import jakarta.inject.Named
import jakarta.inject.Singleton
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID

@Singleton
@Named("local-sms")
class LocalSmsAdapter : DeliveryAdapter {
    override fun send(noticeId: UUID, recipient: RecipientCommand, subject: String, body: String): String {
        val destination = recipient.destination ?: throw NoticeException(NoticeException.Code.INVALID_REQUEST)
        if (destination.startsWith("+000")) throw NoticeException(NoticeException.Code.ADAPTER_UNAVAILABLE)
        return "local-sms:" + digest("$noticeId|$destination|$subject|$body")
    }

    private fun digest(value: String): String = HexFormat.of().formatHex(
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8)), 0, 12,
    )
}
