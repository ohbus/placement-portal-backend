package com.subhrodip.placementportal.access;

import java.util.UUID;

public record DepartmentCommand(UUID institutionId, UUID campusId, String name, boolean active,
                                String reason, String mfaAssurance) {
}
