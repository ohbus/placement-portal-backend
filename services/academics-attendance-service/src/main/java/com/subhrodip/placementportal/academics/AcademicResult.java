package com.subhrodip.placementportal.academics;

import io.micronaut.core.annotation.Introspected;

import java.time.Instant;
import java.util.UUID;

@Introspected
public record AcademicResult(UUID id, UUID institutionId, String state, Instant createdAt) {
}
