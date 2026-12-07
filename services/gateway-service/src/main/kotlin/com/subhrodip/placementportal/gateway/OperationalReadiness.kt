package com.subhrodip.placementportal.gateway

import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton

@Singleton
class OperationalReadiness(
    private val platformAccessClient: PlatformAccessClient?,
    @Value("\${placementportal.readiness.dependencies-ready:false}") private val dependenciesReady: Boolean,
) {
    internal constructor(dependenciesReady: Boolean) : this(null, dependenciesReady)

    fun dependenciesReady(): Boolean {
        if (!dependenciesReady || platformAccessClient == null) return false
        return try {
            platformAccessClient.readiness().status.code == 200
        } catch (_: RuntimeException) {
            false
        }
    }
}
