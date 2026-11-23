package com.subhrodip.placementportal.access;

import io.micronaut.configuration.kafka.annotation.KafkaClient;
import io.micronaut.configuration.kafka.annotation.KafkaKey;
import io.micronaut.configuration.kafka.annotation.Topic;

@KafkaClient
public interface PlatformEventProducer {
    @Topic("topology.institution.v1")
    void institutionCreated(@KafkaKey String key, String payload);

    @Topic("identity.membership.v1")
    void membershipChanged(@KafkaKey String key, String payload);

    @Topic("identity.role.v1")
    void roleChanged(@KafkaKey String key, String payload);

    @Topic("identity.permission.v1")
    void permissionChanged(@KafkaKey String key, String payload);
}
