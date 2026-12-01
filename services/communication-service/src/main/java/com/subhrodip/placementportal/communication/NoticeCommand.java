package com.subhrodip.placementportal.communication;

import java.util.List;
import java.util.UUID;

public record NoticeCommand(
        UUID institutionId,
        String templateName,
        int templateVersion,
        String audience,
        String subject,
        String body,
        List<RecipientCommand> recipients) {
}
