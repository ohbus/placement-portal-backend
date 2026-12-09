package com.subhrodip.placementportal.academics

import com.subhrodip.placementportal.health.Healthcheck
import io.micronaut.runtime.Micronaut
import kotlin.system.exitProcess

object Application {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.contains("--healthcheck")) {
            exitProcess(Healthcheck.probe(defaultPort = 8083))
        }
        Micronaut.run(Application::class.java, *args)
    }
}
