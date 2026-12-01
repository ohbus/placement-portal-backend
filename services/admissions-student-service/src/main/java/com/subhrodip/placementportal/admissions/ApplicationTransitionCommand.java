package com.subhrodip.placementportal.admissions;

import java.util.List;
import java.util.UUID;

public record ApplicationTransitionCommand(UUID institutionId, String action, List<String> requestedItems,
                                           String reason) {
}
