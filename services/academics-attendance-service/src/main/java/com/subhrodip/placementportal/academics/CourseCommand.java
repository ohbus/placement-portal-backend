package com.subhrodip.placementportal.academics;

import io.micronaut.core.annotation.Introspected;

import java.util.List;
import java.util.UUID;

@Introspected
public record CourseCommand(UUID institutionId, String code, String name, double credits, List<UUID> prerequisites) {
}
