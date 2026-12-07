package com.subhrodip.placementportal.audit.privacy

import io.micronaut.http.HttpStatus

class PrivacyRuntimeException(val status: HttpStatus, val code: String, message: String) : RuntimeException(message) {
    fun status(): HttpStatus = status
    fun code(): String = code
}
