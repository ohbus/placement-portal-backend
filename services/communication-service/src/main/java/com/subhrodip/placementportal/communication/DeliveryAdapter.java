package com.subhrodip.placementportal.communication;

import java.util.UUID;

public interface DeliveryAdapter {
    String send(UUID noticeId, RecipientCommand recipient, String subject, String body);
}
