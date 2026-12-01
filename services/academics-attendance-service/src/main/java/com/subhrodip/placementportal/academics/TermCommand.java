package com.subhrodip.placementportal.academics;

import io.micronaut.core.annotation.Introspected;

import java.time.LocalDate;
import java.util.UUID;

@Introspected
public record TermCommand(UUID institutionId, UUID yearId, String name, LocalDate startsOn, LocalDate endsOn) {
}
