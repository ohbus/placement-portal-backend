package com.subhrodip.placementportal.access

import io.micronaut.security.authentication.Authentication
import java.util.UUID
import kotlin.jvm.JvmRecord

@JvmRecord
data class RequestMetadata(val authentication: Authentication, val correlationId: UUID, val causationId: UUID?, val traceparent: String, val reason: String?)
