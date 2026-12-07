package com.subhrodip.placementportal.access

import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.sun.net.httpserver.HttpServer
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.kafka.KafkaContainer
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal class OperationalReadinessTest {
    @Test
    fun everyDependencyMustBeCurrentlyReady() {
        val database = AtomicReference(true)
        val kafka = AtomicReference(true)
        val identity = AtomicReference(true)
        val readiness = OperationalReadiness(true, { database.get() }, { kafka.get() }, { identity.get() })
        assertTrue(readiness.dependenciesReady())
        database.set(false)
        assertFalse(readiness.dependenciesReady())
        database.set(true)
        kafka.set(false)
        assertFalse(readiness.dependenciesReady())
        kafka.set(true)
        identity.set(false)
        assertFalse(readiness.dependenciesReady())
        identity.set(true)
        assertTrue(readiness.dependenciesReady())
        assertFalse(OperationalReadiness(false, { true }, { true }, { true }).dependenciesReady())
        assertFalse(
            OperationalReadiness(
                true,
                { throw IllegalStateException("synthetic") },
                { true },
                { true }
            ).dependenciesReady()
        )
        assertFalse(OperationalReadiness.databaseReady(null))
        assertFalse(OperationalReadiness.kafkaReady(""))
        assertFalse(OperationalReadiness.identityReady(""))
    }

    @Test
    fun identityRequiresCurrentUsablePublicKeysAndSuccessfulHttpStatus() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val body = AtomicReference("{\"keys\":[]}")
        val status = AtomicInteger(200)
        server.createContext("/jwks") { exchange ->
            val bytes = body.get().toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(status.get(), bytes.size.toLong())
            exchange.responseBody.use { output -> output.write(bytes) }
        }
        server.start()
        val url = "http://127.0.0.1:${server.address.port}/jwks"
        try {
            assertFalse(OperationalReadiness.identityReady(url))
            body.set("not-json")
            assertFalse(OperationalReadiness.identityReady(url))
            body.set("{\"keys\":[{\"kty\":\"oct\",\"kid\":\"synthetic\",\"k\":\"c3ludGhldGlj\"}]}")
            assertFalse(OperationalReadiness.identityReady(url))
            body.set("{\"keys\":[${RSAKeyGenerator(2048).keyID("synthetic").generate().toPublicJWK().toJSONString()}]}")
            assertTrue(OperationalReadiness.identityReady(url))
            status.set(503)
            assertFalse(OperationalReadiness.identityReady(url))
        } finally {
            server.stop(0)
        }
        assertFalse(OperationalReadiness.identityReady(url))
    }

    @Test
    fun probesMigratedDatabaseAndKafkaAndRejectsDependencyLoss() {
        assumeTrue(
            "true".equals(
                System.getProperty("TESTCONTAINERS_ENABLED", System.getenv("TESTCONTAINERS_ENABLED")),
                ignoreCase = true
            ),
            "enable Docker-backed readiness verification"
        )
        PostgreSQLContainer("postgres:16-alpine").use { postgres ->
            KafkaContainer("apache/kafka-native:3.8.0").use { kafka ->
                postgres.start()
                kafka.start()
                val database = PGSimpleDataSource()
                database.setURL(postgres.jdbcUrl)
                database.user = postgres.username
                database.password = postgres.password
                assertFalse(OperationalReadiness.databaseReady(database))
                Flyway.configure().dataSource(database).locations("classpath:db/migration").load().migrate()
                assertTrue(OperationalReadiness.databaseReady(database))
                assertTrue(OperationalReadiness.kafkaReady(kafka.bootstrapServers))
                database.connection.use { connection ->
                    connection.createStatement().use { statement ->
                        statement.executeUpdate(
                            "insert into flyway_schema_history(installed_rank, version, description, " +
                                "type, script, checksum, installed_by, execution_time, success) values " +
                                "(99, '99', 'synthetic future', 'SQL', 'V99__synthetic.sql', 0, 'synthetic', 0, true)"
                        )
                        assertFalse(OperationalReadiness.databaseReady(database))
                        statement.executeUpdate("delete from flyway_schema_history where version='99'")
                        statement.executeUpdate("update flyway_schema_history set checksum=0 where version='10'")
                    }
                }
                assertFalse(OperationalReadiness.databaseReady(database))
                val bootstrapServers = kafka.bootstrapServers
                kafka.stop()
                val started = System.nanoTime()
                assertFalse(OperationalReadiness.kafkaReady(bootstrapServers))
                assertTrue(System.nanoTime() - started < 5_000_000_000L)
                postgres.stop()
                assertFalse(OperationalReadiness.databaseReady(database))
            }
        }
    }
}
