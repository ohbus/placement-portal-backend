package com.subhrodip.placementportal.communication;

import jakarta.inject.Singleton;

import java.util.List;

@Singleton
public final class DirectAudienceResolver implements AudienceResolver {
    @Override
    public List<RecipientCommand> resolve(NoticeCommand command) {
        return List.copyOf(command.recipients());
    }
}
