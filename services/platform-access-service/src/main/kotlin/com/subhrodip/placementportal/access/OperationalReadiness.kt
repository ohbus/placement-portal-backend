package com.subhrodip.placementportal.access

import com.nimbusds.jose.jwk.JWKSet
import io.micronaut.context.annotation.Value
import io.micronaut.core.annotation.Nullable
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.apache.kafka.clients.admin.AdminClient
import org.apache.kafka.clients.admin.AdminClientConfig
import org.flywaydb.core.Flyway
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.sql.SQLException
import java.text.ParseException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier
import javax.sql.DataSource

@Singleton
class OperationalReadiness internal constructor(
    private val enabled: Boolean,
    private val database: BooleanSupplier,
    private val kafka: BooleanSupplier,
    private val identity: BooleanSupplier
) {
    @Inject
    constructor(
        @Nullable dataSource: DataSource?,
        @Value("\${placementportal.readiness.dependencies-ready:false}") enabled: Boolean,
        @Value("\${kafka.bootstrap.servers:}") bootstrapServers: String,
        @Value("\${micronaut.security.token.jwt.signatures.jwks.keycloak.url:}") jwksUrl: String
    ) : this(
        enabled,
        databaseProbe(dataSource),
        BooleanSupplier { kafkaReady(bootstrapServers) },
        BooleanSupplier { identityReady(jwksUrl) }
    )

    internal constructor(enabled: Boolean) : this(
        enabled,
        BooleanSupplier { false },
        BooleanSupplier { false },
        BooleanSupplier { false }
    )

    fun dependenciesReady(): Boolean {
        return try {
            enabled && database.asBoolean && kafka.asBoolean && identity.asBoolean
        } catch (_: RuntimeException) {
            false
        }
    }

    companion object {
        private val TIMEOUT = Duration.ofSeconds(1)
        private val HTTP: HttpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()
        private val ADMIN_CLIENTS = ConcurrentHashMap<String, AdminClient>()

        private fun databaseProbe(dataSource: DataSource?): BooleanSupplier {
            val flywayValidated = AtomicBoolean(false)
            return BooleanSupplier {
                if (flywayValidated.get()) selectOne(dataSource)
                else databaseReady(dataSource).also { if (it) flywayValidated.set(true) }
            }
        }

        private fun selectOne(dataSource: DataSource?): Boolean {
            if (dataSource == null) return false
            return try {
                dataSource.connection.use { connection ->
                    connection.prepareStatement("select 1").use { it.executeQuery().use { rs -> rs.next() } }
                }
            } catch (_: SQLException) {
                false
            } catch (_: RuntimeException) {
                false
            }
        }

        internal fun databaseReady(dataSource: DataSource?): Boolean {
            if (!selectOne(dataSource)) return false
            return try {
                val flyway = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                    .ignoreMigrationPatterns(*emptyArray<String>()).load()
                flyway.validateWithResult().validationSuccessful && flyway.info().pending().isEmpty()
            } catch (_: RuntimeException) {
                false
            }
        }

        internal fun kafkaReady(bootstrapServers: String): Boolean {
            if (bootstrapServers.isBlank()) return false
            if (ADMIN_CLIENTS.size > 16) ADMIN_CLIENTS.clear()
            val client = ADMIN_CLIENTS.computeIfAbsent(bootstrapServers) { servers ->
                AdminClient.create(
                    mapOf(
                        AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG to servers,
                        AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG to 1000,
                        AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG to 1000
                    )
                )
            }
            return try {
                client.describeCluster().nodes().get(1, TimeUnit.SECONDS).isNotEmpty()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                evictAdminClient(bootstrapServers, client)
                false
            } catch (_: ExecutionException) {
                evictAdminClient(bootstrapServers, client)
                false
            } catch (_: TimeoutException) {
                evictAdminClient(bootstrapServers, client)
                false
            } catch (_: RuntimeException) {
                evictAdminClient(bootstrapServers, client)
                false
            }
        }

        private fun evictAdminClient(bootstrapServers: String, client: AdminClient) {
            if (ADMIN_CLIENTS.remove(bootstrapServers, client)) {
                try {
                    client.close(Duration.ZERO)
                } catch (_: RuntimeException) {
                }
            }
        }

        internal fun identityReady(jwksUrl: String): Boolean {
            return try {
                val response = HTTP.send(
                    HttpRequest.newBuilder(URI.create(jwksUrl)).timeout(TIMEOUT).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
                )
                response.statusCode() == 200 && JWKSet.parse(response.body()).keys.any { key ->
                    !key.keyID.isNullOrBlank() && key.toPublicJWK() != null
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            } catch (_: IOException) {
                false
            } catch (_: ParseException) {
                false
            } catch (_: RuntimeException) {
                false
            }
        }
    }
}
