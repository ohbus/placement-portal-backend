package com.subhrodip.placementportal.academics
class AcademicException(private val failureCode: String, message: String) : RuntimeException(message) { fun code() = failureCode }
