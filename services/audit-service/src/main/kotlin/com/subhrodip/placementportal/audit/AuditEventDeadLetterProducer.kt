package com.subhrodip.placementportal.audit

import io.micronaut.configuration.kafka.annotation.KafkaClient
import io.micronaut.configuration.kafka.annotation.KafkaKey
import io.micronaut.configuration.kafka.annotation.Topic
import org.apache.kafka.clients.producer.RecordMetadata

@KafkaClient
interface AuditEventDeadLetterProducer {
    @Topic("audit.events.v1.dlq")
    fun deadLetter(@KafkaKey eventId: String, payload: String): RecordMetadata
}
