package com.subhrodip.placementportal.academics;

import io.micronaut.core.annotation.Introspected;

import java.time.LocalDate;
import java.util.UUID;

@Introspected
public record YearCommand(UUID institutionId, String name, LocalDate startsOn, LocalDate endsOn) {
}
