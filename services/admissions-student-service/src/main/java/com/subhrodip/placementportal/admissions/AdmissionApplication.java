package com.subhrodip.placementportal.admissions;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record AdmissionApplication(UUID applicationId, UUID institutionId, UUID cycleId, UUID programmeId,
                                   String state, List<String> requestedItems, Instant createdAt, Instant updatedAt) {
}
