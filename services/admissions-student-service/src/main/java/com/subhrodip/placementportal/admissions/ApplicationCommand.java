package com.subhrodip.placementportal.admissions;

import java.util.List;
import java.util.UUID;

public record ApplicationCommand(UUID institutionId, UUID cycleId, UUID programmeId, String applicantReference,
                                 List<UUID> documentIds) {
}
