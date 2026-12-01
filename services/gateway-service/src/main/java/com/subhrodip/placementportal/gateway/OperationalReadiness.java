package com.subhrodip.placementportal.gateway;

import io.micronaut.context.annotation.Value;
import io.micronaut.http.HttpResponse;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
public final class OperationalReadiness {
    private final boolean dependenciesReady;
    private final PlatformAccessClient platformAccessClient;

    @Inject
    public OperationalReadiness(
            PlatformAccessClient platformAccessClient,
            @Value("${placementportal.readiness.dependencies-ready:false}") boolean dependenciesReady) {
        this.platformAccessClient = platformAccessClient;
        this.dependenciesReady = dependenciesReady;
    }

    OperationalReadiness(boolean dependenciesReady) {
        this(null, dependenciesReady);
    }

    public boolean dependenciesReady() {
        if (!dependenciesReady || platformAccessClient == null) {
            return false;
        }
        try {
            HttpResponse<?> response = platformAccessClient.readiness();
            return response.getStatus().getCode() == 200;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }
}
