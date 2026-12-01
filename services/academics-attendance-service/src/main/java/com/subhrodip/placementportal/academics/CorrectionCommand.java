package com.subhrodip.placementportal.academics;

import io.micronaut.core.annotation.Introspected;

import java.util.UUID;

@Introspected
public record CorrectionCommand(UUID institutionId, UUID markId, String status, String reason) {
}
