package com.subhrodip.placementportal.gateway;

import java.util.UUID;

public record CampusCommand(UUID institutionId, String name, boolean active, String reason, String mfaAssurance) { }
