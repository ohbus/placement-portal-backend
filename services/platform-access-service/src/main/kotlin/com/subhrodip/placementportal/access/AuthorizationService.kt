package com.subhrodip.placementportal.access

import io.micronaut.context.annotation.Value
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import jakarta.transaction.Transactional
import java.sql.Connection
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource

@Singleton
open class AuthorizationService(
    private val dataSource: DataSource,
    @Value("\${MFA_ASSURANCE_SOURCE}") mfaAssuranceSource: String?
) {
    private val mfaAssuranceSource: String

    init {
        if (mfaAssuranceSource.isNullOrBlank()) {
            throw IllegalStateException("MFA assurance source must be configured")
        }
        this.mfaAssuranceSource = mfaAssuranceSource
    }

    open fun principal(authentication: Authentication): Principal {
        val issuer = stringAttribute(authentication, "iss")
        val subject = authentication.name
        if (issuer.isNullOrBlank() || subject.isNullOrBlank()) {
            throw AccessDeniedException(PlatformError.INVALID_TOKEN)
        }
        val superAdmin = hasPlatformSuperAdminRole(authentication)
        val mfa = stringAttribute(authentication, "mfa_assurance")
        val source = stringAttribute(authentication, "mfa_assurance_source")
        val principal = Principal(
            issuer,
            subject,
            superAdmin,
            mfa == "MFA_RECENT" && mfaAssuranceSource == source
        )
        ensurePrincipal(principal)
        return principal
    }

    open fun requireGlobalMutation(authentication: Authentication, reason: String?) {
        AccessReasonValidator.requireValid(reason)
        val principal = principal(authentication)
        requireGlobal(principal)
    }

    open fun requireGlobalRead(authentication: Authentication, reason: String?) {
        AccessReasonValidator.requireValid(reason)
        val principal = principal(authentication)
        requireGlobal(principal)
    }

    private fun requireGlobal(principal: Principal) {
        if (!principal.superAdmin) {
            throw AccessDeniedException(PlatformError.AUTHORIZATION_DENIED)
        }
        if (!principal.mfaRecent) {
            throw AccessDeniedException(PlatformError.MFA_REQUIRED)
        }
    }

    @Transactional
    open fun requireInstitutionRead(authentication: Authentication, institutionId: UUID?, reason: String?) {
        AccessReasonValidator.requireValid(reason)
        val principal = principal(authentication)
        if (principal.superAdmin) {
            if (!principal.mfaRecent) {
                throw AccessDeniedException(PlatformError.MFA_REQUIRED)
            }
            requireActiveInstitution(institutionId)
            return
        }
        if (institutionId == null || !hasMembership(principal, institutionId, "topology.read")) {
            throw AccessDeniedException(PlatformError.RESOURCE_HIDDEN)
        }
    }

    @Transactional
    open fun requireInstitutionMutation(authentication: Authentication, institutionId: UUID?, reason: String?) {
        AccessReasonValidator.requireValid(reason)
        val principal = principal(authentication)
        if (principal.superAdmin) {
            if (!principal.mfaRecent) {
                throw AccessDeniedException(PlatformError.MFA_REQUIRED)
            }
            requireActiveInstitution(institutionId)
            return
        }
        if (institutionId == null || !hasMembership(principal, institutionId, "topology.mutate")) {
            throw AccessDeniedException(PlatformError.AUTHORIZATION_DENIED)
        }
    }

    @Transactional
    open fun requireRelationshipMutation(
        authentication: Authentication,
        sourceInstitutionId: UUID?,
        targetInstitutionId: UUID?,
        reason: String?
    ) {
        AccessReasonValidator.requireValid(reason)
        val principal = principal(authentication)
        if (principal.superAdmin) {
            if (!principal.mfaRecent) {
                throw AccessDeniedException(PlatformError.MFA_REQUIRED)
            }
            requireActiveInstitution(sourceInstitutionId)
            requireActiveInstitution(targetInstitutionId)
            return
        }
        if (sourceInstitutionId == null || targetInstitutionId == null ||
            !hasMembership(principal, sourceInstitutionId, "topology.mutate") ||
            !hasMembership(principal, targetInstitutionId, "topology.mutate")
        ) {
            throw AccessDeniedException(PlatformError.AUTHORIZATION_DENIED)
        }
    }

    @Transactional
    open fun hasInstitutionMembership(authentication: Authentication, institutionId: UUID?): Boolean {
        val principal = principal(authentication)
        return if (principal.superAdmin) {
            principal.mfaRecent && isActiveInstitution(institutionId)
        } else {
            institutionId != null && hasMembership(principal, institutionId, "topology.read")
        }
    }

    private fun requireActiveInstitution(institutionId: UUID?) {
        if (!isActiveInstitution(institutionId)) {
            throw AccessDeniedException(PlatformError.INSTITUTION_INACTIVE)
        }
    }

    private fun isActiveInstitution(institutionId: UUID?): Boolean {
        if (institutionId == null) {
            return false
        }
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement("select active from institutions where institution_id = ?").use { statement ->
                    statement.setObject(1, institutionId)
                    statement.executeQuery().use { resultSet ->
                        return resultSet.next() && resultSet.getBoolean("active")
                    }
                }
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
    }

    private fun hasMembership(principal: Principal, institutionId: UUID, capability: String): Boolean {
        val sql = """
            select 1
            from principals p
            join memberships m on m.principal_id = p.principal_id
            join institutions institution on institution.institution_id = m.institution_id and institution.active
            join roles r on r.role_id = m.role_id and r.active
            join role_permissions rp on rp.role_id = r.role_id
            join permissions permission on permission.permission_id = rp.permission_id and permission.active
            where p.issuer = ? and p.subject = ? and m.institution_id = ? and m.active and permission.capability = ?
            limit 1
            """.trimIndent()
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(sql).use { statement ->
                    var membership = false
                    if (projectionIsFresh(connection)) {
                        statement.setString(1, principal.issuer)
                        statement.setString(2, principal.subject)
                        statement.setObject(3, institutionId)
                        statement.setString(4, capability)
                        statement.executeQuery().use { resultSet ->
                            membership = resultSet.next()
                        }
                    }
                    return membership
                }
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
    }

    private fun projectionIsFresh(connection: Connection): Boolean {
        connection.prepareStatement(
            "select count(*) from authorization_projection_watermarks " +
                "where consumer = ? and stream in (?, ?, ?) and updated_at >= ?"
        ).use { statement ->
            statement.setString(1, PROJECTION_CONSUMER)
            for (index in REQUIRED_PROJECTION_STREAMS.indices) {
                statement.setString(index + 2, REQUIRED_PROJECTION_STREAMS[index])
            }
            statement.setTimestamp(5, Timestamp.from(Instant.now().minus(MAX_PROJECTION_AGE)))
            statement.executeQuery().use { resultSet ->
                return resultSet.next() && resultSet.getInt(1) == REQUIRED_PROJECTION_STREAMS.size
            }
        }
    }

    private fun ensurePrincipal(principal: Principal) {
        val sql = "insert into principals(principal_id, issuer, subject, created_at) values (?, ?, ?, now()) on conflict (issuer, subject) do nothing"
        try {
            dataSource.connection.use { connection ->
                connection.prepareStatement(sql).use { statement ->
                    statement.setObject(1, UUID.randomUUID())
                    statement.setString(2, principal.issuer)
                    statement.setString(3, principal.subject)
                    statement.executeUpdate()
                }
            }
        } catch (e: SQLException) {
            throw PlatformException(PlatformError.DATABASE_UNAVAILABLE, e)
        }
    }

    data class Principal(
        val issuer: String?,
        val subject: String?,
        val superAdmin: Boolean,
        val mfaRecent: Boolean
    ) {
        fun issuer(): String? = issuer
        fun subject(): String? = subject
        fun superAdmin(): Boolean = superAdmin
        fun mfaRecent(): Boolean = mfaRecent
    }

    class AccessDeniedException(error: PlatformError) : PlatformException(error) {
        companion object {
            private const val serialVersionUID = 1L
        }
    }

    companion object {
        private const val PROJECTION_CONSUMER = "platform-access-authorization"
        private val REQUIRED_PROJECTION_STREAMS = listOf("membership", "role", "permission")
        private val MAX_PROJECTION_AGE = Duration.ofMinutes(5)

        private fun stringAttribute(authentication: Authentication, key: String): String? =
            authentication.attributes[key]?.toString()

        private fun hasPlatformSuperAdminRole(authentication: Authentication): Boolean {
            if (authentication.roles.any { it == "platform-super-admin" }) {
                return true
            }
            val realmAccess = authentication.attributes["realm_access"]
            if (realmAccess !is Map<*, *>) {
                return false
            }
            val roles = realmAccess["roles"] as? Collection<*> ?: return false
            return roles.any { it == "platform-super-admin" }
        }
    }
}
