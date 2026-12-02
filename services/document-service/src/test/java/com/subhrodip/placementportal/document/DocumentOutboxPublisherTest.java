package com.subhrodip.placementportal.document;

import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.ResultSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class DocumentOutboxPublisherTest {
    @Test
    void publishesAndMarksAnAvailableEvent() {
        Fixture fixture = new Fixture();
        DocumentOutboxPublisher publisher = new DocumentOutboxPublisher(fixture.dataSource,
                fixture.producer(true));

        publisher.publishAvailable();

        assertEquals(1, fixture.publishedUpdates);
    }

    @Test
    void leavesEventRetryableWhenBrokerDoesNotAcknowledge() {
        Fixture fixture = new Fixture();
        DocumentOutboxPublisher publisher = new DocumentOutboxPublisher(fixture.dataSource,
                fixture.producer(false));

        publisher.publishAvailable();

        assertEquals(0, fixture.publishedUpdates);
    }

    @Test
    void leavesEventRetryableWhenBrokerThrows() {
        Fixture fixture = new Fixture();
        DocumentOutboxPublisher publisher = new DocumentOutboxPublisher(fixture.dataSource,
                fixture.producerThrows());

        publisher.publishAvailable();

        assertEquals(0, fixture.publishedUpdates);
    }

    @Test
    void recordsStorageFailureWithoutEscapingScheduler() {
        DataSource failing = Fixture.proxy(DataSource.class, (proxy, method, args) -> {
            if (method.getName().equals("getConnection")) throw new SQLException("down");
            return Fixture.defaultValue(method.getReturnType());
        });
        Fixture fixture = new Fixture();
        new DocumentOutboxPublisher(failing, fixture.producer(true)).publishAvailable();
        assertEquals(0, fixture.publishedUpdates);
    }

    private static final class Fixture {
        private final UUID eventId = UUID.randomUUID();
        private final UUID documentId = UUID.randomUUID();
        private int publishedUpdates;
        private final DataSource dataSource = proxy(DataSource.class, (proxy, method, args) ->
                method.getName().equals("getConnection") ? connection() : defaultValue(method.getReturnType()));

        private Connection connection() {
            return proxy(Connection.class, (proxy, method, args) -> {
                if (method.getName().equals("prepareStatement")) return statement((String) args[0]);
                return defaultValue(method.getReturnType());
            });
        }

        private PreparedStatement statement(String sql) {
            return proxy(PreparedStatement.class, (proxy, method, args) -> {
                if (method.getName().equals("executeQuery")) {
                    return resultSet();
                }
                if (method.getName().equals("executeUpdate")) {
                    publishedUpdates++;
                    return 1;
                }
                return defaultValue(method.getReturnType());
            });
        }

        private ResultSet resultSet() {
            return proxy(ResultSet.class, new InvocationHandler() {
                private boolean read;

                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    if (method.getName().equals("next")) return !read && (read = true);
                    if (method.getName().equals("getObject")) {
                        return "event_id".equals(args[0]) ? eventId : documentId;
                    }
                    if (method.getName().equals("getString")) return "{}";
                    return defaultValue(method.getReturnType());
                }
            });
        }

        private DocumentEventProducer producer(boolean acknowledge) {
            return proxy(DocumentEventProducer.class, (proxy, method, args) ->
                    acknowledge ? new RecordMetadata(new TopicPartition("documents.events.v1", 0), 0, 0,
                            0L, 0, 0) : null);
        }

        private DocumentEventProducer producerThrows() {
            return proxy(DocumentEventProducer.class, (proxy, method, args) -> {
                throw new IllegalStateException("broker down");
            });
        }

        static <T> T proxy(Class<T> type, InvocationHandler handler) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
        }

        static Object defaultValue(Class<?> type) {
            if (!type.isPrimitive()) return null;
            if (type == boolean.class) return false;
            if (type == int.class) return 0;
            if (type == long.class) return 0L;
            return null;
        }
    }
}
