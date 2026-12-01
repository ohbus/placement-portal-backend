package com.subhrodip.placementportal.access;

import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.sun.net.httpserver.HttpServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class OperationalReadinessTest {
    @Test
    void everyDependencyMustBeCurrentlyReady() {
        AtomicReference<Boolean> database = new AtomicReference<>(true);
        AtomicReference<Boolean> kafka = new AtomicReference<>(true);
        AtomicReference<Boolean> identity = new AtomicReference<>(true);
        OperationalReadiness readiness = new OperationalReadiness(true, database::get, kafka::get, identity::get);
        assertTrue(readiness.dependenciesReady());
        database.set(false);
        assertFalse(readiness.dependenciesReady());
        database.set(true);
        kafka.set(false);
        assertFalse(readiness.dependenciesReady());
        kafka.set(true);
        identity.set(false);
        assertFalse(readiness.dependenciesReady());
        identity.set(true);
        assertTrue(readiness.dependenciesReady());
        assertFalse(new OperationalReadiness(false, () -> true, () -> true, () -> true).dependenciesReady());
        assertFalse(new OperationalReadiness(true, () -> { throw new IllegalStateException("synthetic"); },
                () -> true, () -> true).dependenciesReady());
        assertFalse(OperationalReadiness.databaseReady(null));
        assertFalse(OperationalReadiness.kafkaReady(""));
        assertFalse(OperationalReadiness.identityReady(""));
    }

    @Test
    void identityRequiresCurrentUsablePublicKeysAndSuccessfulHttpStatus() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> body = new AtomicReference<>("{\"keys\":[]}");
        AtomicInteger status = new AtomicInteger(200);
        server.createContext("/jwks", exchange -> {
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), bytes.length);
            try (var output = exchange.getResponseBody()) { output.write(bytes); }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/jwks";
        try {
            assertFalse(OperationalReadiness.identityReady(url));
            body.set("not-json");
            assertFalse(OperationalReadiness.identityReady(url));
            body.set("{\"keys\":[{\"kty\":\"oct\",\"kid\":\"synthetic\",\"k\":\"c3ludGhldGlj\"}]}");
            assertFalse(OperationalReadiness.identityReady(url));
            body.set("{\"keys\":[" + new RSAKeyGenerator(2048).keyID("synthetic")
                    .generate().toPublicJWK().toJSONString() + "]}");
            assertTrue(OperationalReadiness.identityReady(url));
            status.set(503);
            assertFalse(OperationalReadiness.identityReady(url));
        } finally {
            server.stop(0);
        }
        assertFalse(OperationalReadiness.identityReady(url));
    }

    @Test
    void probesMigratedDatabaseAndKafkaAndRejectsDependencyLoss() throws Exception {
        assumeTrue("true".equalsIgnoreCase(System.getProperty("TESTCONTAINERS_ENABLED",
                System.getenv("TESTCONTAINERS_ENABLED"))), "enable Docker-backed readiness verification");
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");
             KafkaContainer kafka = new KafkaContainer("apache/kafka-native:3.8.0")) {
            postgres.start();
            kafka.start();
            PGSimpleDataSource database = new PGSimpleDataSource();
            database.setURL(postgres.getJdbcUrl());
            database.setUser(postgres.getUsername());
            database.setPassword(postgres.getPassword());
            assertFalse(OperationalReadiness.databaseReady(database));
            Flyway.configure().dataSource(database).locations("classpath:db/migration").load().migrate();
            assertTrue(OperationalReadiness.databaseReady(database));
            assertTrue(OperationalReadiness.kafkaReady(kafka.getBootstrapServers()));
            try (Connection connection = database.getConnection(); Statement statement = connection.createStatement()) {
                statement.executeUpdate("insert into flyway_schema_history(installed_rank, version, description, "
                        + "type, script, checksum, installed_by, execution_time, success) values "
                        + "(99, '99', 'synthetic future', 'SQL', 'V99__synthetic.sql', 0, 'synthetic', 0, true)");
                assertFalse(OperationalReadiness.databaseReady(database));
                statement.executeUpdate("delete from flyway_schema_history where version='99'");
                statement.executeUpdate("update flyway_schema_history set checksum=0 where version='10'");
            }
            assertFalse(OperationalReadiness.databaseReady(database));
            String bootstrapServers = kafka.getBootstrapServers();
            kafka.stop();
            long started = System.nanoTime();
            assertFalse(OperationalReadiness.kafkaReady(bootstrapServers));
            assertTrue(System.nanoTime() - started < 5_000_000_000L);
            postgres.stop();
            assertFalse(OperationalReadiness.databaseReady(database));
        }
    }
}
