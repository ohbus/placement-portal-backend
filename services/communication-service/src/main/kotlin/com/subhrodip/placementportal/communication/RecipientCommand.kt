package com.subhrodip.placementportal.communication

import io.micronaut.serde.annotation.Serdeable

@Serdeable
data class RecipientCommand(val subjectReference: String?, val channel: NoticeChannel?, val destination: String?) {
    fun subjectReference() = subjectReference
    fun channel() = channel
    fun destination() = destination
}
