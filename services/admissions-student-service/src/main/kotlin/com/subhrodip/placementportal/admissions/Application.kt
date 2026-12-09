package com.subhrodip.placementportal.admissions

import com.subhrodip.placementportal.health.Healthcheck
import kotlin.system.exitProcess

import com.subhrodip.placementportal.errors.ProblemDetails
import io.micronaut.runtime.Micronaut
import io.micronaut.serde.annotation.SerdeImport

@SerdeImport(ProblemDetails::class)
@SerdeImport(ProblemDetails.Violation::class)
object Application {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.contains("--healthcheck")) {
            exitProcess(Healthcheck.probe(defaultPort = 8082))
        }
        Micronaut.run(Application::class.java, *args)
    }
}
