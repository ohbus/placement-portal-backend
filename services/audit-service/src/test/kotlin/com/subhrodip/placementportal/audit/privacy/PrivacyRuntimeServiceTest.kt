package com.subhrodip.placementportal.audit.privacy

import io.micronaut.http.HttpStatus
import io.micronaut.security.authentication.Authentication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.time.Clock
import java.util.UUID
import javax.sql.DataSource

internal class PrivacyRuntimeServiceTest {
    @Test
    fun selfServiceFailsClosedWithoutValidatedAuthentication() {
        val service = PrivacyRuntimeService(dummyDataSource(), Clock.systemUTC(), "configured-source")

        val exception = assertThrows(PrivacyRuntimeException::class.java) {
            service.submit(
                PrivacyOperations.RequestType.ACCESS,
                PrivacyDtos.RequestCommand(UUID.randomUUID(), UUID.randomUUID()),
                "idempotency-key",
                null,
                UUID.randomUUID(),
            )
        }

        assertEquals(HttpStatus.UNAUTHORIZED, exception.status())
    }

    @Test
    fun administratorOperationFailsClosedWithoutReasonOrMfa() {
        val service = PrivacyRuntimeService(dummyDataSource(), Clock.systemUTC(), "configured-source")

        val exception = assertThrows(PrivacyRuntimeException::class.java) {
            service.governance(
                "privacy-hold",
                PrivacyDtos.GovernanceCommand(UUID.randomUUID(), emptyMap<String, Any>()),
                null,
                "",
                "idempotency-key",
                UUID.randomUUID(),
            )
        }

        assertEquals(HttpStatus.UNAUTHORIZED, exception.status())
    }

    @Test
    fun administratorRoleFailsClosedWithoutFreshMfa() {
        val service = PrivacyRuntimeService(dummyDataSource(), Clock.systemUTC(), "configured-source")

        val adminWithoutMfa = Authentication.build(
            "admin",
            listOf("platform-super-admin"),
            mapOf("iss" to "https://issuer.example"),
        )
        val exception = assertThrows(PrivacyRuntimeException::class.java) {
            service.governance(
                "privacy-holds",
                PrivacyDtos.GovernanceCommand(UUID.randomUUID(), emptyMap<String, Any>()),
                adminWithoutMfa,
                "review",
                "idempotency-key",
                UUID.randomUUID(),
            )
        }

        assertEquals(HttpStatus.FORBIDDEN, exception.status())
    }

    private companion object {
        private fun dummyDataSource(): DataSource =
            Proxy.newProxyInstance(
                DataSource::class.java.classLoader,
                arrayOf(DataSource::class.java),
            ) { _, method, _ ->
                throw UnsupportedOperationException(method.name)
            } as DataSource
    }
}
