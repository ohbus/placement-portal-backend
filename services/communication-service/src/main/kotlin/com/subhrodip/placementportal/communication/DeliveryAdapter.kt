package com.subhrodip.placementportal.communication

import java.util.UUID

interface DeliveryAdapter {
    fun send(noticeId: UUID, recipient: RecipientCommand, subject: String, body: String): String
}
