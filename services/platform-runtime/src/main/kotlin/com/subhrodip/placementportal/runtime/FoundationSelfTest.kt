package com.subhrodip.placementportal.runtime

import java.time.Instant
import java.util.UUID

object FoundationSelfTest {
    @JvmStatic fun main(args: Array<String>) {
        val eventId = UUID.randomUUID(); val institutionId = UUID.randomUUID(); val correlationId = UUID.randomUUID()
        val context = CorrelationContext(correlationId, "00-${"a".repeat(32)}-${"b".repeat(16)}-01", institutionId, "synthetic-actor")
        CloudEventEnvelope(eventId, "student.enrolled", "admissions-student-service", Instant.now(), "student", "v1", UUID.randomUUID(), institutionId, "synthetic-actor", correlationId, UUID.randomUUID(), mapOf("studentId" to UUID.randomUUID().toString()))
        check(DeliveryLedger().accept(eventId))
        val ledger = DeliveryLedger(); check(ledger.accept(eventId)); check(!ledger.accept(eventId))
        val retry = RetryState(0, 2, Instant.EPOCH, null).next(Instant.EPOCH, "DEPENDENCY_DOWN").next(Instant.EPOCH, "DEPENDENCY_DOWN")
        check(retry.exhausted())
        DlqMetadata(eventId, "student.enrolled.v1", 0, 1, 2, Instant.EPOCH, "POISONED", context)
        println("foundation self-check passed")
    }
}
