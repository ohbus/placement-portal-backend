package com.subhrodip.placementportal.communication

import java.util.UUID

internal class RecordingAdapter(var failuresRemaining: Int) : DeliveryAdapter {
    val sent: MutableList<RecipientCommand> = ArrayList()
    var failureCode: NoticeException.Code = NoticeException.Code.ADAPTER_UNAVAILABLE

    override fun send(noticeId: UUID, recipient: RecipientCommand, subject: String, body: String): String {
        if (failuresRemaining-- > 0) {
            throw NoticeException(failureCode)
        }
        sent.add(recipient)
        return "test:$noticeId"
    }
}
