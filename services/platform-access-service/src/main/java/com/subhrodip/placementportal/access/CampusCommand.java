package com.subhrodip.placementportal.access;

import java.util.UUID;

public record CampusCommand(UUID institutionId, String name, boolean active, String reason, String mfaAssurance) {
}
