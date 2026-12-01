package com.subhrodip.placementportal.communication;

import java.util.List;

public interface AudienceResolver {
    List<RecipientCommand> resolve(NoticeCommand command);
}
