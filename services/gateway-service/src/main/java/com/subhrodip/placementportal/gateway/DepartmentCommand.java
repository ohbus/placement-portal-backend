package com.subhrodip.placementportal.gateway;

import java.util.UUID;

public record DepartmentCommand(UUID institutionId, UUID campusId, String name, boolean active,
                                String reason, String mfaAssurance) { }
