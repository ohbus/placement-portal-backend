package com.subhrodip.placementportal.communication;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class RecordingAdapter implements DeliveryAdapter {
    final List<RecipientCommand> sent = new ArrayList<>();
    int failuresRemaining;
    NoticeException.Code failureCode = NoticeException.Code.ADAPTER_UNAVAILABLE;

    RecordingAdapter(int failuresRemaining) {
        this.failuresRemaining = failuresRemaining;
    }

    @Override
    public String send(UUID noticeId, RecipientCommand recipient, String subject, String body) {
        if (failuresRemaining-- > 0) {
            throw new NoticeException(failureCode);
        }
        sent.add(recipient);
        return "test:" + noticeId;
    }
}
