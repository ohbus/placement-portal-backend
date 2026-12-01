package com.subhrodip.placementportal.communication;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class LocalSmsAdapterTest {
    @Test
    void isDeterministicAndFailsForSyntheticUnavailableDestination() {
        LocalSmsAdapter adapter = new LocalSmsAdapter();
        UUID noticeId = UUID.randomUUID();
        RecipientCommand recipient = new RecipientCommand("student", NoticeChannel.SMS, "+919876543210");
        assertEquals(adapter.send(noticeId, recipient, "Subject", "Body"),
                adapter.send(noticeId, recipient, "Subject", "Body"));
        assertEquals(NoticeException.Code.ADAPTER_UNAVAILABLE,
                assertThrows(NoticeException.class, () -> adapter.send(noticeId,
                        new RecipientCommand("student", NoticeChannel.SMS, "+00012345678"), "Subject", "Body")).code());
    }
}
