package com.subhrodip.placementportal.access;

import java.util.UUID;

public record Department(UUID departmentId, UUID institutionId, UUID campusId, String name, boolean active) {
}
