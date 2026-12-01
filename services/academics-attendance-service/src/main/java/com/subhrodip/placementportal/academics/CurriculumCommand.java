package com.subhrodip.placementportal.academics;

import io.micronaut.core.annotation.Introspected;

import java.util.UUID;

@Introspected
public record CurriculumCommand(UUID institutionId, UUID programmeId, String version, boolean active) {
}
