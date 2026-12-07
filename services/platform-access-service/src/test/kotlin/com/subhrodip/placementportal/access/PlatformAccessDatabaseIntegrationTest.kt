package com.subhrodip.placementportal.access

import com.fasterxml.jackson.databind.ObjectMapper
import com.subhrodip.placementportal.errors.GovernedException
import io.micronaut.security.authentication.Authentication
import org.apache.kafka.clients.producer.RecordMetadata
import org.apache.kafka.common.TopicPartition
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.containers.PostgreSQLContainer
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.time.Duration
import java.time.Instant
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal class PlatformAccessDatabaseIntegrationTest {
    @Test
    fun preservesLegacyIdempotencyRowsWhenApplyingNamespaceMigration() {
        assumeTrue(
            "true".equals(
                System.getProperty("TESTCONTAINERS_ENABLED", System.getenv("TESTCONTAINERS_ENABLED")),
                ignoreCase = true
            ),
            "set TESTCONTAINERS_ENABLED=true to run Docker-backed integration coverage"
        )

        PostgreSQLContainer("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .target("9")
                .load()
                .migrate()
            DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
                connection.prepareStatement(
                    "insert into idempotency_records(idempotency_key, intent_hash, result_json, created_at) " +
                        "values (?, ?, '{}'::jsonb, now())"
                ).use { statement ->
                    statement.setString(1, "legacy-key-1")
                    statement.setString(2, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
                    statement.executeUpdate()
                }
            }
            Flyway.configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .load()
                .migrate()
            DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
                connection.prepareStatement(
                    "select operation, scope_type, idempotency_key from idempotency_records " +
                        "where idempotency_key = ?"
                ).use { statement ->
                    statement.setString(1, "legacy-key-1")
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals("legacy", result.getString("operation"))
                        assertEquals("LEGACY", result.getString("scope_type"))
                        assertEquals("legacy-key-1", result.getString("idempotency_key"))
                    }
                }
            }
        }
    }

    @Test
    fun migratesReliabilityColumnsAndPreservesOutboxState() {
        assumeTrue(
            "true".equals(
                System.getProperty("TESTCONTAINERS_ENABLED", System.getenv("TESTCONTAINERS_ENABLED")),
                ignoreCase = true
            ),
            "set TESTCONTAINERS_ENABLED=true to run Docker-backed integration coverage"
        )

        PostgreSQLContainer("postgres:16-alpine").use { postgres ->
            postgres.start()
            Flyway.configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .load()
                .migrate()

            DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
                connection.createStatement().use { statement ->
                    assertTrue(hasColumn(connection, "outbox_events", "retry_status"))
                    assertTrue(hasColumn(connection, "outbox_events", "error_name"))
                    assertTrue(hasColumn(connection, "audit_records", "scope_institution_id"))
                    assertTrue(hasColumn(connection, "audit_records", "actor_issuer"))
                    assertTrue(hasColumn(connection, "audit_records", "scope_type"))
                    assertTrue(hasColumn(connection, "inbox_events", "retry_status"))
                    assertEquals("YES", columnNullability(connection, "inbox_events", "processed_at"))
                    assertTrue(hasColumn(connection, "inbox_events", "topic"))
                    assertTrue(hasColumn(connection, "inbox_events", "payload"))
                    assertTrue(hasColumn(connection, "inbox_events", "max_attempts"))
                    assertTrue(hasColumn(connection, "inbox_events", "next_retry_at"))
                    assertTrue(hasColumn(connection, "inbox_events", "dead_lettered_at"))
                    assertTrue(hasColumn(connection, "inbox_events", "processing_started_at"))
                    assertTrue(hasTable(connection, "authorization_projection_watermarks"))
                    assertTrue(hasColumn(connection, "authorization_projection_watermarks", "stream"))
                    assertTrue(hasTable(connection, "authorization_event_quarantine"))
                    assertTrue(hasConstraint(connection, "inbox_events", "inbox_events_attempts_bounds"))
                    assertTrue(hasConstraint(connection, "inbox_events", "inbox_events_retry_status_values"))

                    statement.executeUpdate(
                        "insert into outbox_events (event_id, topic, event_key, payload, available_at) " +
                            "values ('00000000-0000-0000-0000-000000000099', 'topology.campus.v1', " +
                            "'00000000-0000-0000-0000-000000000001', '{}'::jsonb, now())"
                    )
                    statement.executeUpdate(
                        "update outbox_events set attempts = 1, retry_status = 'RETRY_PENDING', " +
                            "error_code = 'COMMUNICATION_ERROR', error_name = 'OUTBOX_PUBLISH_FAILED' " +
                            "where event_id = '00000000-0000-0000-0000-000000000099'"
                    )

                    statement.executeQuery(
                        "select retry_status, error_name from outbox_events " +
                            "where event_id = '00000000-0000-0000-0000-000000000099'"
                    ).use { result ->
                        assertTrue(result.next())
                        assertEquals("RETRY_PENDING", result.getString("retry_status"))
                        assertEquals("OUTBOX_PUBLISH_FAILED", result.getString("error_name"))
                    }
                }
            }

            val dataSource = dataSource(postgres)
            seedTopology(dataSource)
            val topology = TopologyService(
                dataSource,
                ObjectMapper(),
                AuthorizationService(dataSource, "synthetic-test-only")
            )
            val admin = Authentication.build(
                "admin-subject",
                listOf("platform-super-admin"),
                mapOf(
                    "iss" to "https://issuer.example/realms/hei",
                    "mfa_assurance" to "MFA_RECENT",
                    "mfa_assurance_source" to "synthetic-test-only"
                )
            )
            val correlationId = UUID.fromString("00000000-0000-0000-0000-000000000010")
            val university = UUID.fromString("00000000-0000-0000-0000-000000000001")
            val college = UUID.fromString("00000000-0000-0000-0000-000000000003")
            val secondCollege = UUID.fromString("00000000-0000-0000-0000-000000000004")

            val missingScope = assertThrows(PlatformException::class.java) {
                topology.listCampuses(admin, null, 25, null, "support", correlationId, null)
            }
            assertEquals(PlatformError.INVALID_REQUEST, missingScope.error())
            val invalidPagination = assertThrows(PlatformException::class.java) {
                topology.listCampuses(admin, university, 0, null, "support", correlationId, null)
            }
            assertEquals(PlatformError.PAGINATION_INVALID, invalidPagination.error())
            val invalidCursor = assertThrows(PlatformException::class.java) {
                topology.listCampuses(admin, university, 25, "not-a-uuid", "support", correlationId, null)
            }
            assertEquals(PlatformError.INVALID_CURSOR, invalidCursor.error())

            val campus = CampusCommand(university, "North Campus", true, "support", "MFA_RECENT")
            val firstCampus = topology.createCampus(
                admin, campus, "campus-key-1", correlationId,
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
            )
            val duplicateCampus = topology.createCampus(admin, campus, "campus-key-1", correlationId, null)
            assertEquals(firstCampus.campus().campusId(), duplicateCampus.campus().campusId())
            assertTrue(duplicateCampus.duplicate())

            val sharedKeyCampus = topology.createCampus(
                admin, CampusCommand(college, "Shared-Key Campus", true, "support", "MFA_RECENT"),
                "shared-key-1", correlationId, null
            )
            assertFalse(sharedKeyCampus.duplicate())
            val sharedKeySecondTenant = topology.createCampus(
                admin,
                CampusCommand(secondCollege, "Shared-Key Second Tenant Campus", true, "support", "MFA_RECENT"),
                "shared-key-1",
                correlationId,
                null
            )
            assertFalse(sharedKeySecondTenant.duplicate())
            val sharedKeyDepartment = topology.createDepartment(
                admin,
                DepartmentCommand(
                    university,
                    firstCampus.campus().campusId(),
                    "Shared-Key Department",
                    true,
                    "support",
                    "MFA_RECENT"
                ),
                "shared-key-1",
                correlationId,
                null
            )
            assertFalse(sharedKeyDepartment.duplicate())
            dataSource.connection.use { connection ->
                connection.prepareStatement("select count(*) from idempotency_records where idempotency_key = ?")
                    .use { statement ->
                        statement.setString(1, "shared-key-1")
                        statement.executeQuery().use { result ->
                            assertTrue(result.next())
                            assertEquals(3, result.getInt(1))
                        }
                    }
            }
            val reasonConflict = assertThrows(PlatformException::class.java) {
                topology.createCampus(
                    admin,
                    CampusCommand(university, "North Campus", true, "different-purpose", "MFA_RECENT"),
                    "campus-key-1",
                    correlationId,
                    null
                )
            }
            assertEquals(PlatformError.IDEMPOTENCY_CONFLICT, reasonConflict.error())

            val concurrentCampus = CampusCommand(university, "Concurrent Campus", true, "concurrent-create", "MFA_RECENT")
            val start = CountDownLatch(1)
            Executors.newFixedThreadPool(2).use { executor ->
                val firstConcurrent = executor.submit(Callable {
                    start.await()
                    topology.createCampus(admin, concurrentCampus, "concurrent-campus-key", correlationId, null)
                })
                val secondConcurrent = executor.submit(Callable {
                    start.await()
                    topology.createCampus(admin, concurrentCampus, "concurrent-campus-key", correlationId, null)
                })
                start.countDown()
                val firstResult = firstConcurrent.get()
                val secondResult = secondConcurrent.get()
                assertNotEquals(firstResult.duplicate(), secondResult.duplicate())
                assertEquals(firstResult.campus().campusId(), secondResult.campus().campusId())
            }
            dataSource.connection.use { connection ->
                connection.prepareStatement("select count(*) from campuses where name = 'Concurrent Campus'")
                    .use { statement ->
                        statement.executeQuery().use { result ->
                            assertTrue(result.next())
                            assertEquals(1, result.getInt(1))
                        }
                    }
            }

            val department = DepartmentCommand(
                university, firstCampus.campus().campusId(), "Computer Science", true, "support", "MFA_RECENT"
            )
            topology.createDepartment(admin, department, "department-key-1", correlationId, null)
            topology.createRelationship(
                admin,
                RelationshipCommand(college, university, "AFFILIATED_WITH", true, "support", "MFA_RECENT"),
                "relationship-key-1",
                correlationId,
                null
            )
            topology.createRelationship(
                admin,
                RelationshipCommand(secondCollege, university, "AFFILIATED_WITH", true, "support", "MFA_RECENT"),
                "relationship-key-2",
                correlationId,
                null
            )
            assertEquals(2, topology.listCampuses(admin, university, 25, null, "support", correlationId, null).items().size)
            assertEquals(
                2,
                topology.listDepartments(admin, university, 25, null, "support", correlationId, null).items().size
            )
            assertEquals(
                1,
                topology.listRelationships(admin, college, 25, null, "support", correlationId, null).items().size
            )

            val invalidRelationship = assertThrows(PlatformException::class.java) {
                topology.createRelationship(
                    admin,
                    RelationshipCommand(university, college, "AFFILIATED_WITH", true, "support", "MFA_RECENT"),
                    "relationship-key-3",
                    correlationId,
                    null
                )
            }
            assertEquals(PlatformError.TOPOLOGY_RELATIONSHIP_INVALID, invalidRelationship.error())

            val operator = Authentication.build(
                "operator-subject",
                listOf("institution-operator"),
                mapOf("iss" to "https://issuer.example/realms/hei")
            )
            val otherUniversity = UUID.fromString("00000000-0000-0000-0000-000000000002")
            val crossTenant = assertThrows(PlatformException::class.java) {
                topology.listCampuses(operator, otherUniversity, 25, null, "support", correlationId, null)
            }
            assertEquals(PlatformError.RESOURCE_HIDDEN, crossTenant.error(), crossTenant::toString)

            val topologyController = TopologyController(topology)
            val deniedResponse = topologyController.listCampuses(
                operator, otherUniversity, 25, null, "support", correlationId.toString(),
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
            )
            assertEquals(PlatformError.RESOURCE_HIDDEN.status().code, deniedResponse.status.code)

            val institutionService = InstitutionService(
                dataSource,
                ObjectMapper(),
                AuthorizationService(dataSource, "synthetic-test-only")
            )
            val institutionCommand = InstitutionCommand(
                "  Concurrent University  ", "UNIVERSITY", null, "support institution", "MFA_RECENT"
            )
            val institutionStart = CountDownLatch(1)
            Executors.newFixedThreadPool(2).use { executor ->
                val firstInstitution = executor.submit(Callable {
                    institutionStart.await()
                    institutionService.create(
                        admin, institutionCommand, "institution-key-1", correlationId, correlationId, null
                    )
                })
                val secondInstitution = executor.submit(Callable {
                    institutionStart.await()
                    institutionService.create(
                        admin, institutionCommand, "institution-key-1", correlationId, correlationId, null
                    )
                })
                institutionStart.countDown()
                val firstResult = firstInstitution.get()
                val secondResult = secondInstitution.get()
                assertNotEquals(firstResult.duplicate(), secondResult.duplicate())
                assertEquals(firstResult.institution().institutionId(), secondResult.institution().institutionId())
                assertEquals("Concurrent University", firstResult.institution().name())
            }
            val institutionReasonConflict = assertThrows(PlatformException::class.java) {
                institutionService.create(
                    admin,
                    InstitutionCommand(
                        "Concurrent University", "UNIVERSITY", null, "different institution purpose", "MFA_RECENT"
                    ),
                    "institution-key-1",
                    correlationId,
                    correlationId,
                    null
                )
            }
            assertEquals(PlatformError.IDEMPOTENCY_CONFLICT, institutionReasonConflict.error())
            dataSource.connection.use { connection ->
                connection.prepareStatement("select count(*) from institutions where name = 'Concurrent University'")
                    .use { statement ->
                        statement.executeQuery().use { result ->
                            assertTrue(result.next())
                            assertEquals(1, result.getInt(1))
                        }
                    }
            }
            val globalPage = institutionService.list(admin, 25, null, "support", correlationId, null)
            assertEquals(5, globalPage.items().size)
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeUpdate(
                        "update institutions set active = false where institution_id = '00000000-0000-0000-0000-000000000002'"
                    )
                }
            }
            assertEquals(5, institutionService.list(admin, 25, null, "support", correlationId, null).items().size)
            val inactiveRead = assertThrows(PlatformException::class.java) {
                topology.listCampuses(admin, otherUniversity, 25, null, "support", correlationId, null)
            }
            assertEquals(PlatformError.INSTITUTION_INACTIVE, inactiveRead.error())
            val inactiveMutation = assertThrows(PlatformException::class.java) {
                topology.createCampus(
                    admin,
                    CampusCommand(otherUniversity, "Inactive Campus", true, "support", "MFA_RECENT"),
                    "inactive-campus-key",
                    correlationId,
                    null
                )
            }
            assertEquals(PlatformError.INSTITUTION_INACTIVE, inactiveMutation.error())
            val inactiveRelationship = assertThrows(PlatformException::class.java) {
                topology.createRelationship(
                    admin,
                    RelationshipCommand(college, otherUniversity, "AFFILIATED_WITH", true, "support", "MFA_RECENT"),
                    "inactive-relationship-key",
                    correlationId,
                    null
                )
            }
            assertEquals(PlatformError.INSTITUTION_INACTIVE, inactiveRelationship.error())
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeUpdate(
                        "update institutions set active = true where institution_id = '00000000-0000-0000-0000-000000000002'"
                    )
                }
            }
            val withoutMfa = Authentication.build(
                "admin-without-mfa",
                listOf("platform-super-admin"),
                mapOf("iss" to "https://issuer.example/realms/hei")
            )
            val missingMfa = assertThrows(PlatformException::class.java) {
                institutionService.list(withoutMfa, 25, null, "support", correlationId, null)
            }
            assertEquals(PlatformError.MFA_REQUIRED, missingMfa.error())

            val listener = AuthorizationProjectionListener(
                dataSource,
                ObjectMapper(),
                AuthorizationService(dataSource, "synthetic-test-only")
            )
            val membershipEvent = membershipPayload(
                UUID.fromString("00000000-0000-0000-0000-000000000020"),
                "00000000-0000-0000-0000-000000000020",
                "00000000-0000-0000-0000-000000000002",
                "00000000-0000-0000-0000-000000000002"
            )
            listener.membershipChanged(membershipEvent)
            listener.membershipChanged(
                "{\"id\":\"00000000-0000-0000-0000-000000000020\",\"data\":{" +
                    "\"principalId\":\"00000000-0000-0000-0000-000000000020\"," +
                    "\"institutionId\":\"00000000-0000-0000-0000-000000000002\"," +
                    "\"roleId\":\"00000000-0000-0000-0000-000000000002\",\"active\":false}}"
            )
            listener.roleChanged(
                rolePayload(
                    UUID.fromString("00000000-0000-0000-0000-000000000021"),
                    UUID.fromString("00000000-0000-0000-0000-000000000002")
                )
            )
            listener.permissionChanged(
                permissionPayload(
                    UUID.fromString("00000000-0000-0000-0000-000000000022"),
                    UUID.fromString("00000000-0000-0000-0000-000000000101")
                )
            )
            listener.roleChanged("not-json")
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select raw_payload, payload_digest, error_code, error_name " +
                        "from authorization_event_quarantine where raw_payload = ?"
                ).use { statement ->
                    statement.setString(1, "not-json")
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals("not-json", result.getString("raw_payload"))
                        assertEquals(
                            "0c21a879c732a67910d80988df4919d794f6a070aab610ef865032a28046b021",
                            result.getString("payload_digest")
                        )
                        assertEquals("DATA_CONSISTENCY_ERROR", result.getString("error_code"))
                        assertEquals("EVENT_CORRUPT", result.getString("error_name"))
                    }
                }
            }
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("select count(*) from roles").use { result ->
                        assertTrue(result.next())
                        assertEquals(4, result.getInt(1))
                    }
                }
            }

            val projectedOperator = Authentication.build(
                "projection-subject",
                listOf("institution-operator"),
                mapOf("iss" to "https://issuer.example/realms/hei")
            )
            val authorization = AuthorizationService(dataSource, "synthetic-test-only")
            assertTrue(authorization.hasInstitutionMembership(projectedOperator, otherUniversity))
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeUpdate(
                        "update institutions set active = false where institution_id = '00000000-0000-0000-0000-000000000002'"
                    )
                }
            }
            assertFalse(authorization.hasInstitutionMembership(projectedOperator, otherUniversity))
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeUpdate(
                        "update institutions set active = true where institution_id = '00000000-0000-0000-0000-000000000002'"
                    )
                }
            }
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeUpdate(
                        "update authorization_projection_watermarks set updated_at = now() - interval '6 minutes' " +
                            "where stream = 'membership'"
                    )
                }
            }
            assertFalse(authorization.hasInstitutionMembership(projectedOperator, otherUniversity))

            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "select active from memberships " +
                            "where principal_id = '00000000-0000-0000-0000-000000000020'"
                    ).use { result ->
                        assertTrue(result.next())
                        assertTrue(result.getBoolean("active"))
                    }
                }
            }
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "select count(*) from inbox_events " +
                            "where event_id = '00000000-0000-0000-0000-000000000020' " +
                            "and consumer = 'platform-access-authorization'"
                    ).use { result ->
                        assertTrue(result.next())
                        assertEquals(1, result.getInt(1))
                    }
                }
            }

            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "select count(*) from outbox_events " +
                            "where topic like 'topology.%' and event_id <> '00000000-0000-0000-0000-000000000099'"
                    ).use { result ->
                        assertTrue(result.next())
                        assertEquals(9, result.getInt(1))
                    }
                }
            }

            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "select count(*) from audit_records " +
                            "where action = 'topology.institution.list' and outcome = 'SUCCESS'"
                    ).use { result ->
                        assertTrue(result.next())
                        assertEquals(2, result.getInt(1))
                    }
                }
            }

            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "select count(*) from audit_records " +
                            "where action = 'topology.campus.list' and outcome = 'SUCCESS'"
                    ).use { result ->
                        assertTrue(result.next())
                        assertEquals(1, result.getInt(1))
                    }
                }
            }

            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery(
                        "select count(*) from audit_records " +
                            "where action = 'topology.campus.list' and outcome = 'DENIED'"
                    ).use { result ->
                        assertTrue(result.next())
                        assertEquals(1, result.getInt(1))
                    }
                }
            }

            val auditSearch = AuditSearchService(dataSource, AuthorizationService(dataSource, "synthetic-test-only"))
            val auditFrom = Instant.now().minus(Duration.ofDays(1)).toString()
            val auditTo = Instant.now().plus(Duration.ofDays(1)).toString()
            val legacyAuditId = UUID.fromString("00000000-0000-0000-0000-000000000098")
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    """
                    insert into audit_records(audit_id, actor_id, actor_issuer, actor_subject, action, outcome,
                        reason, correlation_id, traceparent, created_at, scope_type, scope_institution_id)
                    values (?, ?, ?, ?, ?, 'SUCCESS', ?, ?, ?, now(), null, null)
                    """.trimIndent()
                ).use { statement ->
                    statement.setObject(1, legacyAuditId)
                    statement.setString(2, "legacy-subject")
                    statement.setString(3, "https://issuer.example/realms/hei")
                    statement.setString(4, "legacy-subject")
                    statement.setString(5, "legacy.audit")
                    statement.setString(6, "legacy row")
                    statement.setObject(7, correlationId)
                    statement.setString(8, null)
                    statement.executeUpdate()
                }
            }
            val legacyAuditPage = auditSearch.search(
                admin, 10, null, auditFrom, auditTo, null, null, "legacy.audit", "SUCCESS",
                null, null, null, null, "support audit", correlationId, null
            )
            assertTrue(legacyAuditPage.items().isEmpty())

            val auditPage = auditSearch.search(
                admin, 10, null, auditFrom, auditTo, null, "admin-subject",
                "topology.institution.list", "SUCCESS", correlationId, null, null,
                "GLOBAL_PROVIDER", "support audit", correlationId, null
            )
            assertTrue(auditPage.items().all { it.scope() == "GLOBAL_PROVIDER" })
            assertTrue(auditPage.items().none { it.action() == "audit.search" && it.outcome() == "SUCCESS" })
            assertTrue(auditPage.items().all { it.actorIssuer() != null })

            val firstAuditPage = auditSearch.search(
                admin, 1, null, auditFrom, auditTo, null, null,
                null, null, null, null, null, null, "support audit", correlationId, null
            )
            assertTrue(firstAuditPage.items().all { it.scope() == "GLOBAL_PROVIDER" })
            assertTrue(firstAuditPage.hasNext())
            val secondAuditPage = auditSearch.search(
                admin, 1, firstAuditPage.nextCursor(), auditFrom, auditTo,
                null, null, null, null, null, null, null, null, "support audit", correlationId, null
            )
            assertTrue(secondAuditPage.items().none { it.auditId() == firstAuditPage.items()[0].auditId() })

            val institutionAudit = auditSearch.search(
                admin, 10, null, auditFrom, auditTo, null, null,
                "topology.campus.create", "SUCCESS", null, null, university,
                "INSTITUTION", "support audit", correlationId, null
            )
            assertTrue(institutionAudit.items().all { it.scope() == "INSTITUTION" })
            assertTrue(institutionAudit.items().all { it.institutionId() == university })

            val missingInstitutionScope = assertThrows(PlatformException::class.java) {
                auditSearch.search(
                    admin, 10, null, auditFrom, auditTo, null, null,
                    null, null, null, null, university, "GLOBAL_PROVIDER", "support audit", correlationId, null
                )
            }
            assertEquals(PlatformError.INVALID_REQUEST, missingInstitutionScope.error())
            val missingInstitutionId = assertThrows(PlatformException::class.java) {
                auditSearch.search(
                    admin, 10, null, auditFrom, auditTo, null, null,
                    null, null, null, null, null, "INSTITUTION", "support audit", correlationId, null
                )
            }
            assertEquals(PlatformError.INVALID_REQUEST, missingInstitutionId.error())

            val missingBounds = assertThrows(PlatformException::class.java) {
                auditSearch.search(
                    admin, 10, null, null, "2030-01-01T00:00:00Z", null, null,
                    null, null, null, null, null, null, "support audit", correlationId, null
                )
            }
            assertEquals(PlatformError.INVALID_REQUEST, missingBounds.error())
            val invalidAuditPagination = assertThrows(PlatformException::class.java) {
                auditSearch.search(
                    admin, 0, null, auditFrom, auditTo, null, null,
                    null, null, null, null, null, null, "support audit", correlationId, null
                )
            }
            assertEquals(PlatformError.PAGINATION_INVALID, invalidAuditPagination.error())
            val missingReason = assertThrows(PlatformException::class.java) {
                auditSearch.search(
                    admin, 10, null, auditFrom, auditTo,
                    null, null, null, null, null, null, null, null, null, correlationId, null
                )
            }
            assertEquals(PlatformError.ACCESS_REASON_REQUIRED, missingReason.error())

            val failFirstPublish = AtomicBoolean(true)
            val recoveringProducer = Proxy.newProxyInstance(
                PlatformAccessDatabaseIntegrationTest::class.java.classLoader,
                arrayOf(PlatformEventProducer::class.java)
            ) { _, method, _ ->
                if (method.name == "campusCreated" && failFirstPublish.getAndSet(false)) {
                    throw RuntimeException("synthetic broker outage")
                }
                RecordMetadata(TopicPartition("topology.campus.v1", 0), 0, 0, 0L, 0, 0)
            } as PlatformEventProducer
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeUpdate(
                        "update outbox_events set published_at = now(), retry_status = 'PUBLISHED' where published_at is null"
                    )
                    statement.executeUpdate(
                        "insert into outbox_events(event_id, topic, event_key, payload, attempts, available_at, " +
                            "retryable, max_attempts, retry_status) values " +
                            "('00000000-0000-0000-0000-000000000030', 'topology.campus.v1', 'campus-retry', '{}'::jsonb, 0, now(), true, 3, 'PENDING')"
                    )
                }
            }
            val publisher = OutboxPublisher(dataSource, recoveringProducer)
            publisher.publishAvailable()
            assertOutboxState(
                dataSource, "00000000-0000-0000-0000-000000000030", "RETRY_PENDING",
                "OUTBOX_PUBLISH_FAILED", "RETRYABLE"
            )
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeUpdate(
                        "update outbox_events set available_at = now() where event_id = '00000000-0000-0000-0000-000000000030'"
                    )
                    statement.executeUpdate(
                        "insert into outbox_events(event_id, topic, event_key, payload, attempts, available_at, " +
                            "correlation_id, traceparent, retryable, max_attempts, retry_status) values " +
                            "('00000000-0000-0000-0000-000000000031', 'unknown.topic.v1', 'bad-event', '{}'::jsonb, 0, now(), " +
                            "'00000000-0000-0000-0000-000000000010', " +
                            "'00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01', true, 1, 'PENDING')"
                    )
                }
            }
            publisher.publishAvailable()
            assertOutboxState(dataSource, "00000000-0000-0000-0000-000000000030", "PUBLISHED", null, null)
            assertOutboxState(
                dataSource, "00000000-0000-0000-0000-000000000031", "DEAD_LETTER",
                "EVENT_CORRUPT", "MALFORMED"
            )
        }
    }

    @Test
    fun rejectsAuditRecordUpdatesAndDeletes() {
        migratedPostgres().use { postgres ->
            val auditId = UUID.fromString("00000000-0000-0000-0000-000000000099")
            val correlationId = UUID.fromString("00000000-0000-0000-0000-000000000010")
            DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
                connection.prepareStatement(
                    "insert into audit_records " +
                        "(audit_id, actor_id, action, outcome, reason, correlation_id, created_at) " +
                        "values (?, ?, 'audit.test', 'SUCCESS', ?, ?, now())"
                ).use { statement ->
                    statement.setObject(1, auditId)
                    statement.setString(2, "synthetic-audit-actor")
                    statement.setString(3, "immutability test")
                    statement.setObject(4, correlationId)
                    statement.executeUpdate()
                }
            }

            val updateFailure = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
                .use { connection ->
                    connection.prepareStatement("update audit_records set reason = 'tampered' where audit_id = ?")
                        .use { statement ->
                            statement.setObject(1, auditId)
                            assertThrows(SQLException::class.java) { statement.executeUpdate() }
                        }
                }
            assertEquals("55000", updateFailure.sqlState)

            val deleteFailure = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
                .use { connection ->
                    connection.prepareStatement("delete from audit_records where audit_id = ?").use { statement ->
                        statement.setObject(1, auditId)
                        assertThrows(SQLException::class.java) { statement.executeUpdate() }
                    }
                }
            assertEquals("55000", deleteFailure.sqlState)

            val truncateFailure = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
                .use { connection ->
                    connection.createStatement().use { statement ->
                        assertThrows(SQLException::class.java) { statement.executeUpdate("truncate table audit_records") }
                    }
                }
            assertEquals("55000", truncateFailure.sqlState)

            DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
                connection.prepareStatement("select action, reason from audit_records where audit_id = ?")
                    .use { statement ->
                        statement.setObject(1, auditId)
                        statement.executeQuery().use { result ->
                            assertTrue(result.next())
                            assertEquals("audit.test", result.getString("action"))
                            assertEquals("immutability test", result.getString("reason"))
                            assertFalse(result.next())
                        }
                    }
            }
        }
    }

    @Test
    fun retriesDueAuthorizationProjection() {
        migratedPostgres().use { postgres ->
            val dataSource = dataSource(postgres)
            seedTopology(dataSource)
            val listener = AuthorizationProjectionListener(
                dataSource,
                ObjectMapper(),
                AuthorizationService(dataSource, "synthetic-test-only")
            )
            val eventId = UUID.fromString("00000000-0000-0000-0000-000000000060")
            val payload = membershipPayload(
                eventId,
                "00000000-0000-0000-0000-000000000020",
                "00000000-0000-0000-0000-000000000002",
                "00000000-0000-0000-0000-000000000002"
            )
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "insert into inbox_events(event_id, consumer, topic, payload, " +
                        "processed_at, attempts, max_attempts, retry_status, next_retry_at) values (?, ?, ?, cast(? as jsonb), " +
                        "null, 1, 5, 'RETRY_PENDING', now() - interval '1 second')"
                ).use { statement ->
                    statement.setObject(1, eventId)
                    statement.setString(2, "platform-access-authorization")
                    statement.setString(3, "identity.membership.v1")
                    statement.setString(4, payload)
                    statement.executeUpdate()
                }
            }

            listener.retryDueProjections()

            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select retry_status, processed_at from inbox_events where event_id = ? and consumer = ?"
                ).use { statement ->
                    statement.setObject(1, eventId)
                    statement.setString(2, "platform-access-authorization")
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals("PROCESSED", result.getString("retry_status"))
                        assertNotNull(result.getTimestamp("processed_at"))
                    }
                }
            }
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select count(*) from memberships where principal_id = ? and institution_id = ? and role_id = ? and active"
                ).use { statement ->
                    statement.setObject(1, UUID.fromString("00000000-0000-0000-0000-000000000020"))
                    statement.setObject(2, UUID.fromString("00000000-0000-0000-0000-000000000002"))
                    statement.setObject(3, UUID.fromString("00000000-0000-0000-0000-000000000002"))
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals(1, result.getInt(1))
                    }
                }
            }
        }
    }

    @Test
    fun deadLettersCorruptDueAuthorizationProjection() {
        migratedPostgres().use { postgres ->
            val dataSource = dataSource(postgres)
            seedTopology(dataSource)
            val listener = AuthorizationProjectionListener(
                dataSource,
                ObjectMapper(),
                AuthorizationService(dataSource, "synthetic-test-only")
            )
            val eventId = UUID.fromString("00000000-0000-0000-0000-000000000070")
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "insert into inbox_events(event_id, consumer, topic, payload, " +
                        "processed_at, attempts, max_attempts, retry_status, next_retry_at) values (?, ?, " +
                        "'identity.membership.v1', '{}'::jsonb, null, 1, 5, 'RETRY_PENDING', now() - interval '1 second')"
                ).use { statement ->
                    statement.setObject(1, eventId)
                    statement.setString(2, "platform-access-authorization")
                    statement.executeUpdate()
                }
            }

            listener.retryDueProjections()

            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select retry_status from inbox_events where event_id = ? and consumer = ?"
                ).use { statement ->
                    statement.setObject(1, eventId)
                    statement.setString(2, "platform-access-authorization")
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals("DEAD_LETTERED", result.getString("retry_status"))
                    }
                }
            }
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select count(*) from authorization_event_quarantine where topic = ? and error_name = ?"
                ).use { statement ->
                    statement.setString(1, "identity.membership.v1")
                    statement.setString(2, "EVENT_CORRUPT")
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals(1, result.getInt(1))
                    }
                }
            }
        }
    }

    @Test
    fun replaysDeadLetterOnceAndAuditsOutcome() {
        migratedPostgres().use { postgres ->
            val dataSource = dataSource(postgres)
            seedTopology(dataSource)
            val listener = AuthorizationProjectionListener(
                dataSource,
                ObjectMapper(),
                AuthorizationService(dataSource, "synthetic-test-only")
            )
            val eventId = UUID.fromString("00000000-0000-0000-0000-000000000061")
            val correlationId = UUID.fromString("00000000-0000-0000-0000-000000000062")
            val admin = Authentication.build(
                "synthetic-replay-subject",
                listOf("platform-super-admin"),
                mapOf(
                    "iss" to "https://issuer.example/realms/hei",
                    "mfa_assurance" to "MFA_RECENT",
                    "mfa_assurance_source" to "synthetic-test-only"
                )
            )
            val payload = membershipPayload(
                eventId,
                "00000000-0000-0000-0000-000000000020",
                "00000000-0000-0000-0000-000000000002",
                "00000000-0000-0000-0000-000000000002"
            )
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "insert into inbox_events(event_id, consumer, topic, payload, " +
                        "processed_at, attempts, max_attempts, retry_status, dead_lettered_at, replay_eligible) values (?, ?, ?, cast(? as jsonb), " +
                        "null, 5, 5, 'DEAD_LETTERED', now(), true)"
                ).use { statement ->
                    statement.setObject(1, eventId)
                    statement.setString(2, "platform-access-authorization")
                    statement.setString(3, "identity.membership.v1")
                    statement.setString(4, payload)
                    statement.executeUpdate()
                }
            }
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "insert into authorization_event_quarantine(" +
                        "quarantine_id, event_id, consumer, topic, raw_payload, payload_digest, error_code, error_name, " +
                        "attempts, max_attempts, retry_status, dead_lettered_at, created_at, updated_at) " +
                        "values (?, ?, ?, ?, ?, ?, ?, ?, 5, 5, 'DEAD_LETTERED', now(), now(), now())"
                ).use { statement ->
                    statement.setObject(1, UUID.randomUUID())
                    statement.setObject(2, eventId)
                    statement.setString(3, "platform-access-authorization")
                    statement.setString(4, "identity.membership.v1")
                    statement.setString(5, payload)
                    statement.setString(6, sha256(payload))
                    statement.setString(7, "DATA_CONSISTENCY_ERROR")
                    statement.setString(8, "EVENT_CORRUPT")
                    statement.executeUpdate()
                }
            }
            listener.replay(
                eventId,
                admin,
                "synthetic replay",
                correlationId,
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
            )

            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select retry_status, processed_at from inbox_events where event_id = ? and consumer = ?"
                ).use { statement ->
                    statement.setObject(1, eventId)
                    statement.setString(2, "platform-access-authorization")
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals("PROCESSED", result.getString("retry_status"))
                        assertNotNull(result.getTimestamp("processed_at"))
                    }
                }
            }
            assertReplayAudit(dataSource, eventId, correlationId, "SUCCESS", 1)

            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select retry_status, replayed_at, replay_actor, replay_reason " +
                        "from authorization_event_quarantine where event_id = ?"
                ).use { statement ->
                    statement.setObject(1, eventId)
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals("REPLAYED", result.getString("retry_status"))
                        assertNotNull(result.getTimestamp("replayed_at"))
                        assertEquals("synthetic-replay-subject", result.getString("replay_actor"))
                        assertEquals("synthetic replay", result.getString("replay_reason"))
                    }
                }
            }

            assertEquals(
                1,
                countMembership(
                    dataSource,
                    "00000000-0000-0000-0000-000000000020",
                    "00000000-0000-0000-0000-000000000002",
                    "00000000-0000-0000-0000-000000000002"
                )
            )
            listener.retryDueProjections()
            assertEquals(
                1,
                countMembership(
                    dataSource,
                    "00000000-0000-0000-0000-000000000020",
                    "00000000-0000-0000-0000-000000000002",
                    "00000000-0000-0000-0000-000000000002"
                )
            )

            val duplicateReplay = assertThrows(GovernedException::class.java) {
                listener.replay(
                    eventId,
                    admin,
                    "synthetic replay",
                    correlationId,
                    "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
                )
            }
            assertEquals("DUPLICATE_EVENT", duplicateReplay.message)
            assertReplayAudit(dataSource, eventId, correlationId, "SUCCESS", 1)
            assertReplayAudit(dataSource, eventId, correlationId, "DENIED", 1)
        }
    }

    companion object {
        private fun assertOutboxState(
            dataSource: PGSimpleDataSource,
            eventId: String,
            retryStatus: String,
            errorName: String?,
            failureClass: String?
        ) {
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select published_at, retry_status, error_name, failure_class from outbox_events where event_id = ?"
                ).use { statement ->
                    statement.setObject(1, UUID.fromString(eventId))
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        if (retryStatus == "PUBLISHED") {
                            assertTrue(result.getTimestamp("published_at") != null)
                        }
                        assertEquals(retryStatus, result.getString("retry_status"))
                        if (errorName != null) {
                            assertEquals(errorName, result.getString("error_name"))
                            assertEquals(failureClass, result.getString("failure_class"))
                        }
                    }
                }
            }
        }

        private fun dataSource(postgres: PostgreSQLContainer<*>): PGSimpleDataSource {
            val dataSource = PGSimpleDataSource()
            dataSource.setURL(postgres.jdbcUrl)
            dataSource.user = postgres.username
            dataSource.password = postgres.password
            return dataSource
        }

        private fun migratedPostgres(): PostgreSQLContainer<*> {
            assumeTrue(
                "true".equals(
                    System.getProperty("TESTCONTAINERS_ENABLED", System.getenv("TESTCONTAINERS_ENABLED")),
                    ignoreCase = true
                ),
                "set TESTCONTAINERS_ENABLED=true to run Docker-backed integration coverage"
            )
            val postgres = PostgreSQLContainer("postgres:16-alpine")
            postgres.start()
            Flyway.configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .load()
                .migrate()
            return postgres
        }

        private fun membershipPayload(
            eventId: UUID,
            principalId: String,
            institutionId: String,
            roleId: String
        ): String {
            return "{\"specversion\":\"1.0\",\"id\":\"$eventId\",\"type\":\"identity.membership.changed\",\"source\":\"platform-access-service\",\"time\":\"2026-01-01T00:00:00Z\",\"subject\":\"membership\",\"schemaVersion\":\"v1\",\"aggregateId\":\"$roleId\",\"institutionId\":\"$institutionId\",\"actorId\":\"synthetic-test\",\"correlationId\":\"$eventId\",\"causationId\":\"$eventId\",\"datacontenttype\":\"application/json\",\"data\":{\"principalId\":\"$principalId\",\"institutionId\":\"$institutionId\",\"roleId\":\"$roleId\",\"active\":true}}"
        }

        private fun rolePayload(eventId: UUID, roleId: UUID): String {
            return "{\"specversion\":\"1.0\",\"id\":\"$eventId\",\"type\":\"identity.role.changed\",\"source\":\"platform-access-service\",\"time\":\"2026-01-01T00:00:00Z\",\"subject\":\"role\",\"schemaVersion\":\"v1\",\"aggregateId\":\"$roleId\",\"institutionId\":\"00000000-0000-0000-0000-000000000002\",\"actorId\":\"synthetic-test\",\"correlationId\":\"$eventId\",\"causationId\":\"$eventId\",\"datacontenttype\":\"application/json\",\"data\":{\"roleId\":\"$roleId\",\"name\":\"institution-operator\",\"active\":true}}"
        }

        private fun permissionPayload(eventId: UUID, permissionId: UUID): String {
            return "{\"specversion\":\"1.0\",\"id\":\"$eventId\",\"type\":\"identity.permission.changed\",\"source\":\"platform-access-service\",\"time\":\"2026-01-01T00:00:00Z\",\"subject\":\"permission\",\"schemaVersion\":\"v1\",\"aggregateId\":\"$permissionId\",\"institutionId\":\"00000000-0000-0000-0000-000000000002\",\"actorId\":\"synthetic-test\",\"correlationId\":\"$eventId\",\"causationId\":\"$eventId\",\"datacontenttype\":\"application/json\",\"data\":{\"permissionId\":\"$permissionId\",\"capability\":\"topology.read\",\"active\":true}}"
        }

        private fun sha256(value: String): String {
            return try {
                val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
                HexFormat.of().formatHex(digest)
            } catch (exception: NoSuchAlgorithmException) {
                throw IllegalStateException(exception)
            }
        }

        private fun countMembership(
            dataSource: PGSimpleDataSource,
            principalId: String,
            institutionId: String,
            roleId: String
        ): Int {
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select count(*) from memberships where principal_id = ? and institution_id = ? and role_id = ? and active"
                ).use { statement ->
                    statement.setObject(1, UUID.fromString(principalId))
                    statement.setObject(2, UUID.fromString(institutionId))
                    statement.setObject(3, UUID.fromString(roleId))
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        return result.getInt(1)
                    }
                }
            }
        }

        private fun assertReplayAudit(
            dataSource: PGSimpleDataSource,
            eventId: UUID,
            correlationId: UUID,
            outcome: String,
            expectedCount: Int
        ) {
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "select count(*) from audit_records where action = ? and target_id = ? and correlation_id = ? and outcome = ?"
                ).use { statement ->
                    statement.setString(1, "authorization.projection.replay")
                    statement.setObject(2, eventId)
                    statement.setObject(3, correlationId)
                    statement.setString(4, outcome)
                    statement.executeQuery().use { result ->
                        assertTrue(result.next())
                        assertEquals(expectedCount, result.getInt(1))
                    }
                }
            }
        }

        private fun seedTopology(dataSource: PGSimpleDataSource) {
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeUpdate(
                        "insert into institutions(institution_id, name, type, active, created_at, updated_at) " +
                            "values ('00000000-0000-0000-0000-000000000001', 'University One', 'UNIVERSITY', true, now(), now()), " +
                            "('00000000-0000-0000-0000-000000000002', 'University Two', 'UNIVERSITY', true, now(), now()), " +
                            "('00000000-0000-0000-0000-000000000003', 'College One', 'COLLEGE', true, now(), now()), " +
                            "('00000000-0000-0000-0000-000000000004', 'College Two', 'COLLEGE', true, now(), now())"
                    )
                    statement.executeUpdate(
                        "insert into principals(principal_id, issuer, subject, created_at) values " +
                            "('00000000-0000-0000-0000-000000000010', 'https://issuer.example/realms/hei', 'operator-subject', now())"
                    )
                    statement.executeUpdate(
                        "insert into principals(principal_id, issuer, subject, created_at) values " +
                            "('00000000-0000-0000-0000-000000000020', 'https://issuer.example/realms/hei', 'projection-subject', now())"
                    )
                    statement.executeUpdate(
                        "insert into memberships(membership_id, principal_id, institution_id, role_id, active, created_at) " +
                            "values ('00000000-0000-0000-0000-000000000011', '00000000-0000-0000-0000-000000000010', " +
                            "'00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002', true, now())"
                    )
                    statement.executeUpdate(
                        "insert into authorization_projection_watermarks(consumer, stream, last_event_id, updated_at) " +
                            "values ('platform-access-authorization', 'membership', '00000000-0000-0000-0000-000000000041', now()), " +
                            "('platform-access-authorization', 'role', '00000000-0000-0000-0000-000000000042', now()), " +
                            "('platform-access-authorization', 'permission', '00000000-0000-0000-0000-000000000043', now())"
                    )
                }
            }
        }

        private fun hasColumn(connection: Connection, table: String, column: String): Boolean {
            connection.prepareStatement(
                "select 1 from information_schema.columns where table_name = ? and column_name = ?"
            ).use { statement ->
                statement.setString(1, table)
                statement.setString(2, column)
                statement.executeQuery().use { result -> return result.next() }
            }
        }

        private fun columnNullability(connection: Connection, table: String, column: String): String {
            connection.prepareStatement(
                "select is_nullable from information_schema.columns where table_name = ? and column_name = ?"
            ).use { statement ->
                statement.setString(1, table)
                statement.setString(2, column)
                statement.executeQuery().use { result ->
                    assertTrue(result.next())
                    return result.getString("is_nullable")
                }
            }
        }

        private fun hasTable(connection: Connection, table: String): Boolean {
            connection.prepareStatement("select 1 from information_schema.tables where table_name = ?")
                .use { statement ->
                    statement.setString(1, table)
                    statement.executeQuery().use { result -> return result.next() }
                }
        }

        private fun hasConstraint(connection: Connection, table: String, constraint: String): Boolean {
            connection.prepareStatement(
                "select 1 from pg_constraint constraint_info " +
                    "join pg_class table_info on table_info.oid = constraint_info.conrelid " +
                    "where table_info.relname = ? and constraint_info.conname = ?"
            ).use { statement ->
                statement.setString(1, table)
                statement.setString(2, constraint)
                statement.executeQuery().use { result -> return result.next() }
            }
        }
    }
}
