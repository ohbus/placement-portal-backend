package com.subhrodip.placementportal.academics;

import io.micronaut.core.annotation.Introspected;

import java.time.LocalDate;
import java.util.UUID;

@Introspected
public record SessionCommand(UUID institutionId, UUID offeringId, LocalDate sessionDate) {
}
