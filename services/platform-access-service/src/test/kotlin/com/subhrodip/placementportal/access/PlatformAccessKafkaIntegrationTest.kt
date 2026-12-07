package com.subhrodip.placementportal.access

import org.apache.kafka.clients.admin.AdminClient
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.testcontainers.kafka.KafkaContainer
import java.time.Duration
import java.util.Properties
import java.util.UUID

internal class PlatformAccessKafkaIntegrationTest {
    @Test
    fun recoversFromUnavailableBrokerAndDeduplicatesEventIdentity() {
        assumeTrue(
            "true".equals(
                System.getProperty("TESTCONTAINERS_ENABLED", System.getenv("TESTCONTAINERS_ENABLED")),
                ignoreCase = true
            ),
            "set TESTCONTAINERS_ENABLED=true to run Docker-backed integration coverage"
        )

        KafkaContainer("apache/kafka-native:3.8.0").use { kafka ->
            kafka.start()
            val topic = "topology.integration.v1"
            createTopic(kafka.bootstrapServers, topic)
            val eventId = UUID.randomUUID().toString()

            assertThrows(Exception::class.java) { send("127.0.0.1:1", topic, eventId) }
            send(kafka.bootstrapServers, topic, eventId)
            send(kafka.bootstrapServers, topic, eventId)

            val consumerProperties = Properties()
            consumerProperties[ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG] = kafka.bootstrapServers
            consumerProperties[ConsumerConfig.GROUP_ID_CONFIG] = "platform-access-integration-${UUID.randomUUID()}"
            consumerProperties[ConsumerConfig.AUTO_OFFSET_RESET_CONFIG] = "earliest"
            consumerProperties[ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG] = StringDeserializer::class.java.name
            consumerProperties[ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG] = StringDeserializer::class.java.name
            KafkaConsumer<String, String>(consumerProperties).use { consumer ->
                consumer.subscribe(listOf(topic))
                val records = consumer.poll(Duration.ofSeconds(10))
                val processedEventIds = HashSet<String>()
                records.forEach { record -> processedEventIds.add(record.value()) }
                assertEquals(1, processedEventIds.size)
                assertEquals(eventId, processedEventIds.iterator().next())
            }
        }
    }

    companion object {
        private fun createTopic(bootstrapServers: String, topic: String) {
            val properties = Properties()
            properties[ProducerConfig.BOOTSTRAP_SERVERS_CONFIG] = bootstrapServers
            AdminClient.create(properties).use { admin ->
                admin.createTopics(listOf(NewTopic(topic, 1, 1.toShort()))).all().get()
            }
        }

        private fun send(bootstrapServers: String, topic: String, eventId: String) {
            val properties = Properties()
            properties[ProducerConfig.BOOTSTRAP_SERVERS_CONFIG] = bootstrapServers
            properties[ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG] = StringSerializer::class.java.name
            properties[ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG] = StringSerializer::class.java.name
            properties[ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG] = "1000"
            properties[ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG] = "1500"
            KafkaProducer<String, String>(properties).use { producer ->
                producer.send(ProducerRecord(topic, eventId, eventId)).get()
            }
        }
    }
}
