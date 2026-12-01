package com.subhrodip.placementportal.communication;

public record RecipientCommand(String subjectReference, NoticeChannel channel, String destination) {
}
