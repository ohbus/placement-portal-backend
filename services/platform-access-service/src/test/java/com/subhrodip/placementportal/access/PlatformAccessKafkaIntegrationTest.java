package com.subhrodip.placementportal.access;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.testcontainers.kafka.KafkaContainer;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PlatformAccessKafkaIntegrationTest {
    @Test
    void recoversFromUnavailableBrokerAndDeduplicatesEventIdentity() throws Exception {
        assumeTrue("true".equalsIgnoreCase(System.getProperty("TESTCONTAINERS_ENABLED",
                        System.getenv("TESTCONTAINERS_ENABLED"))),
                "set TESTCONTAINERS_ENABLED=true to run Docker-backed integration coverage");

        try (KafkaContainer kafka = new KafkaContainer("apache/kafka-native:3.8.0")) {
            kafka.start();
            String topic = "topology.integration.v1";
            createTopic(kafka.getBootstrapServers(), topic);
            String eventId = UUID.randomUUID().toString();

            assertThrows(Exception.class, () -> send("127.0.0.1:1", topic, eventId));
            send(kafka.getBootstrapServers(), topic, eventId);
            send(kafka.getBootstrapServers(), topic, eventId);

            Properties consumerProperties = new Properties();
            consumerProperties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
            consumerProperties.put(ConsumerConfig.GROUP_ID_CONFIG, "platform-access-integration-" + UUID.randomUUID());
            consumerProperties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            consumerProperties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
            consumerProperties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
            try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(consumerProperties)) {
                consumer.subscribe(List.of(topic));
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofSeconds(10));
                Set<String> processedEventIds = new HashSet<>();
                records.forEach(record -> processedEventIds.add(record.value()));
                assertEquals(1, processedEventIds.size());
                assertEquals(eventId, processedEventIds.iterator().next());
            }
        }
    }

    private static void createTopic(String bootstrapServers, String topic) throws Exception {
        Properties properties = new Properties();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        try (AdminClient admin = AdminClient.create(properties)) {
            admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1))).all().get();
        }
    }

    private static void send(String bootstrapServers, String topic, String eventId) throws Exception {
        Properties properties = new Properties();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, "1000");
        properties.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "1500");
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(properties)) {
            producer.send(new ProducerRecord<>(topic, eventId, eventId)).get();
        }
    }
}
