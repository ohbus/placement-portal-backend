package com.subhrodip.placementportal.admissions

class AdmissionException(private val failure: AdmissionError) : RuntimeException() {
    fun error() = failure
}
