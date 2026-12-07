package com.subhrodip.placementportal.communication

import java.util.UUID

data class StoredRecipient(
    val recipientId: UUID,
    val subjectReference: String,
    val channel: NoticeChannel,
    val destination: String,
    val state: DeliveryState,
    val attempts: Int,
    val externalReference: String?
) {
    fun recipientId() = recipientId
    fun subjectReference() = subjectReference
    fun channel() = channel
    fun destination() = destination
    fun state() = state
    fun attempts() = attempts
    fun externalReference() = externalReference
}
