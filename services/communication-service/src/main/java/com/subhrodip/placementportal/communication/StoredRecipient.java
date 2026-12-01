package com.subhrodip.placementportal.communication;

import java.util.UUID;

public record StoredRecipient(
        UUID recipientId,
        String subjectReference,
        NoticeChannel channel,
        String destination,
        DeliveryState state,
        int attempts,
        String externalReference) {
}
