package com.subhrodip.placementportal.communication

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.UUID

internal class LocalSmsAdapterTest {
    @Test
    fun isDeterministicAndFailsForSyntheticUnavailableDestination() {
        val adapter = LocalSmsAdapter()
        val noticeId = UUID.randomUUID()
        val recipient = RecipientCommand("student", NoticeChannel.SMS, "+919876543210")
        assertEquals(
            adapter.send(noticeId, recipient, "Subject", "Body"),
            adapter.send(noticeId, recipient, "Subject", "Body")
        )
        assertEquals(
            NoticeException.Code.ADAPTER_UNAVAILABLE,
            assertThrows(NoticeException::class.java) {
                adapter.send(
                    noticeId,
                    RecipientCommand("student", NoticeChannel.SMS, "+00012345678"),
                    "Subject",
                    "Body"
                )
            }.code()
        )
    }
}
