package com.subhrodip.placementportal.academics;

import io.micronaut.core.annotation.Introspected;

import java.util.UUID;

@Introspected
public record RegistrationCommand(UUID institutionId, UUID studentId, UUID offeringId) {
}
