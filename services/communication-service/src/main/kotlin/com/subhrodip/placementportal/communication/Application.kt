package com.subhrodip.placementportal.communication

import com.subhrodip.placementportal.health.Healthcheck
import kotlin.system.exitProcess

import io.micronaut.runtime.Micronaut

object Application {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.contains("--healthcheck")) {
            exitProcess(Healthcheck.probe(defaultPort = 8086))
        }
        Micronaut.run(Application::class.java, *args)
    }
}
