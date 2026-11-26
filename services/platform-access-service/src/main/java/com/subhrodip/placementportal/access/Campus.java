package com.subhrodip.placementportal.access;

import java.util.UUID;

public record Campus(UUID campusId, UUID institutionId, String name, boolean active) {
}
