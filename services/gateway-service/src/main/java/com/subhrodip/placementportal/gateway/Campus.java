package com.subhrodip.placementportal.gateway;

import java.util.UUID;

public record Campus(UUID campusId, UUID institutionId, String name, boolean active) { }
