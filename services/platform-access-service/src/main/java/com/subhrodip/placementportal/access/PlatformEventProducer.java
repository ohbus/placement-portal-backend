package com.subhrodip.placementportal.access;

import io.micronaut.configuration.kafka.annotation.KafkaClient;
import io.micronaut.configuration.kafka.annotation.KafkaKey;
import io.micronaut.configuration.kafka.annotation.Topic;
import org.apache.kafka.clients.producer.RecordMetadata;

@KafkaClient
public interface PlatformEventProducer {
    @Topic("topology.institution.v1")
    RecordMetadata institutionCreated(@KafkaKey String key, String payload);

    @Topic("identity.membership.v1")
    RecordMetadata membershipChanged(@KafkaKey String key, String payload);

    @Topic("identity.role.v1")
    RecordMetadata roleChanged(@KafkaKey String key, String payload);

    @Topic("identity.permission.v1")
    RecordMetadata permissionChanged(@KafkaKey String key, String payload);

    @Topic("topology.campus.v1")
    RecordMetadata campusCreated(@KafkaKey String key, String payload);

    @Topic("topology.department.v1")
    RecordMetadata departmentCreated(@KafkaKey String key, String payload);

    @Topic("topology.relationship.v1")
    RecordMetadata relationshipCreated(@KafkaKey String key, String payload);

    @Topic("platform.events.v1.dlq")
    RecordMetadata deadLetter(@KafkaKey String key, String payload);
}
