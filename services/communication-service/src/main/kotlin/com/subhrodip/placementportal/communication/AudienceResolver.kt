package com.subhrodip.placementportal.communication

interface AudienceResolver {
    fun resolve(command: NoticeCommand): List<RecipientCommand>
}
