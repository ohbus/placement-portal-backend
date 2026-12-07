package com.subhrodip.placementportal.runtime

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class DeliveryLedger {
    private val processed = ConcurrentHashMap.newKeySet<UUID>()
    fun accept(eventId: UUID): Boolean = processed.add(eventId)
}
