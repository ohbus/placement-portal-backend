package com.subhrodip.placementportal.admissions;

import java.time.Instant;
import java.util.UUID;

public record AdmissionCycleCommand(UUID institutionId, String name, Instant opensAt, Instant closesAt) {
}
