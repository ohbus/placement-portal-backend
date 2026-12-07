package com.subhrodip.placementportal.access

import io.micronaut.configuration.kafka.annotation.KafkaClient
import io.micronaut.configuration.kafka.annotation.KafkaKey
import io.micronaut.configuration.kafka.annotation.Topic
import org.apache.kafka.clients.producer.RecordMetadata

@KafkaClient
interface PlatformEventProducer {
    @Topic("topology.institution.v1")
    fun institutionCreated(@KafkaKey key: String, payload: String): RecordMetadata?

    @Topic("identity.membership.v1")
    fun membershipChanged(@KafkaKey key: String, payload: String): RecordMetadata?

    @Topic("identity.role.v1")
    fun roleChanged(@KafkaKey key: String, payload: String): RecordMetadata?

    @Topic("identity.permission.v1")
    fun permissionChanged(@KafkaKey key: String, payload: String): RecordMetadata?

    @Topic("topology.campus.v1")
    fun campusCreated(@KafkaKey key: String, payload: String): RecordMetadata?

    @Topic("topology.department.v1")
    fun departmentCreated(@KafkaKey key: String, payload: String): RecordMetadata?

    @Topic("topology.relationship.v1")
    fun relationshipCreated(@KafkaKey key: String, payload: String): RecordMetadata?

    @Topic("platform.events.v1.dlq")
    fun deadLetter(@KafkaKey key: String, payload: String): RecordMetadata?
}
