package com.subhrodip.placementportal.access;

import com.nimbusds.jose.jwk.JWKSet;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.flywaydb.core.Flyway;

import javax.sql.DataSource;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.SQLException;
import java.text.ParseException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

@Singleton
public final class OperationalReadiness {
    private static final Duration TIMEOUT = Duration.ofSeconds(1);
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final boolean enabled;
    private final BooleanSupplier database;
    private final BooleanSupplier kafka;
    private final BooleanSupplier identity;

    @Inject
    public OperationalReadiness(
            @Nullable DataSource dataSource,
            @Value("${placementportal.readiness.dependencies-ready:false}") boolean enabled,
            @Value("${kafka.bootstrap.servers:}") String bootstrapServers,
            @Value("${micronaut.security.token.jwt.signatures.jwks.keycloak.url:}") String jwksUrl) {
        this(enabled, () -> databaseReady(dataSource), () -> kafkaReady(bootstrapServers),
                () -> identityReady(jwksUrl));
    }

    OperationalReadiness(boolean enabled) {
        this(enabled, () -> false, () -> false, () -> false);
    }

    OperationalReadiness(boolean enabled, BooleanSupplier database, BooleanSupplier kafka, BooleanSupplier identity) {
        this.enabled = enabled;
        this.database = database;
        this.kafka = kafka;
        this.identity = identity;
    }

    public boolean dependenciesReady() {
        try {
            return enabled && database.getAsBoolean() && kafka.getAsBoolean() && identity.getAsBoolean();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static boolean databaseReady(DataSource dataSource) {
        if (dataSource == null) return false;
        try (Connection connection = dataSource.getConnection()) {
            if (!connection.isValid(1)) return false;
            Flyway flyway = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                    .ignoreMigrationPatterns(new String[0]).load();
            return flyway.validateWithResult().validationSuccessful && flyway.info().pending().length == 0;
        } catch (SQLException | RuntimeException unavailable) {
            return false;
        }
    }

    static boolean kafkaReady(String bootstrapServers) {
        try {
            AdminClient client = AdminClient.create(Map.of(
                    AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                    AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, 1000,
                    AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, 1000));
            try {
                return !client.describeCluster().nodes().get(1, TimeUnit.SECONDS).isEmpty();
            } finally {
                client.close(Duration.ZERO);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException | RuntimeException unavailable) {
            return false;
        }
    }

    static boolean identityReady(String jwksUrl) {
        try {
            HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(jwksUrl))
                    .timeout(TIMEOUT).GET().build(), HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 && JWKSet.parse(response.body()).getKeys().stream()
                    .anyMatch(key -> key.getKeyID() != null && !key.getKeyID().isBlank() && key.toPublicJWK() != null);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException | ParseException | RuntimeException unavailable) {
            return false;
        }
    }
}
