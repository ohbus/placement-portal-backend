package com.subhrodip.placementportal.communication

import jakarta.inject.Singleton

@Singleton
class DirectAudienceResolver : AudienceResolver {
    override fun resolve(command: NoticeCommand): List<RecipientCommand> = command.recipients?.toList() ?: emptyList()
}
