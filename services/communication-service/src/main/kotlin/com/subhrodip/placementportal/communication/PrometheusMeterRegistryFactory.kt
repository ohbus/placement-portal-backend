package com.subhrodip.placementportal.communication

import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.micronaut.context.annotation.Factory
import jakarta.inject.Singleton

@Factory
class PrometheusMeterRegistryFactory {
    @Singleton
    fun prometheusMeterRegistry() = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
}
