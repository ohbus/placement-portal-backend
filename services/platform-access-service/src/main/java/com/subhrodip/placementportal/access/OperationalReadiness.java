package com.subhrodip.placementportal.access;

import io.micronaut.context.annotation.Value;
import io.micronaut.core.annotation.Nullable;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

@Singleton
public final class OperationalReadiness {
    private final boolean dependenciesReady;
    private final DataSource dataSource;

    @Inject
    public OperationalReadiness(
            @Nullable DataSource dataSource,
            @Value("${placementportal.readiness.dependencies-ready:false}") boolean dependenciesReady) {
        this.dataSource = dataSource;
        this.dependenciesReady = dependenciesReady;
    }

    OperationalReadiness(boolean dependenciesReady) {
        this(null, dependenciesReady);
    }

    public boolean dependenciesReady() {
        if (!dependenciesReady || dataSource == null) {
            return false;
        }
        try (Connection connection = dataSource.getConnection()) {
            return connection.isValid(1);
        } catch (SQLException unavailable) {
            return false;
        }
    }
}
