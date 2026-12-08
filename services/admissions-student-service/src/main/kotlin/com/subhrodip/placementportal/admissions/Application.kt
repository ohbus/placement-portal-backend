package com.subhrodip.placementportal.admissions

import com.subhrodip.placementportal.errors.ProblemDetails
import io.micronaut.runtime.Micronaut
import io.micronaut.serde.annotation.SerdeImport

@SerdeImport(ProblemDetails::class)
@SerdeImport(ProblemDetails.Violation::class)
object Application {
    @JvmStatic
    fun main(args: Array<String>) {
        Micronaut.run(Application::class.java, *args)
    }
}
