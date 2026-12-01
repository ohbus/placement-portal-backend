package com.subhrodip.placementportal.academics;

import io.micronaut.core.annotation.Introspected;

import java.util.UUID;

@Introspected
public record MarkCommand(UUID institutionId, UUID sessionId, UUID studentId, String status) {
}
