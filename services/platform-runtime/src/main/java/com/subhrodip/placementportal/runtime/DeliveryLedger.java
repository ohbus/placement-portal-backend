package com.subhrodip.placementportal.runtime;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public final class DeliveryLedger {
    private final Set<UUID> processed = new HashSet<>();

    public boolean accept(UUID eventId) {
        if (eventId == null) throw new IllegalArgumentException("event id is required");
        return processed.add(eventId);
    }
}
