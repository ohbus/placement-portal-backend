package com.subhrodip.placementportal.runtime

import java.time.Instant

data class IdempotencyRecord(val key: String, val intentHash: String, val originalResult: Map<String, Any>, val createdAt: Instant) {
    init { require(key.length in 8..128 && intentHash.matches(Regex("[a-f0-9]{64}"))) { "idempotency metadata is invalid" } }
    fun key() = key; fun intentHash() = intentHash; fun originalResult() = originalResult; fun createdAt() = createdAt
}
