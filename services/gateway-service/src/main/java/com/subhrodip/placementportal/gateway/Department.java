package com.subhrodip.placementportal.gateway;

import java.util.UUID;

public record Department(UUID departmentId, UUID institutionId, UUID campusId, String name, boolean active) { }
