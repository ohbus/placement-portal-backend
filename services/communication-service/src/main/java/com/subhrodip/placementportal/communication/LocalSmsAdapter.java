package com.subhrodip.placementportal.communication;

import jakarta.inject.Named;
import jakarta.inject.Singleton;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

@Singleton
@Named("local-sms")
public final class LocalSmsAdapter implements DeliveryAdapter {
    @Override
    public String send(UUID noticeId, RecipientCommand recipient, String subject, String body) {
        if (recipient.destination().startsWith("+000")) {
            throw new NoticeException(NoticeException.Code.ADAPTER_UNAVAILABLE);
        }
        return "local-sms:" + digest(noticeId + "|" + recipient.destination() + "|" + subject + "|" + body);
    }

    private static String digest(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 12);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required", exception);
        }
    }
}
