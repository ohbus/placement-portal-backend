package com.subhrodip.placementportal.assessment

import io.micronaut.context.ApplicationContext
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.authentication.Authentication
import io.micronaut.security.token.jwt.generator.JwtTokenGenerator
import org.apache.kafka.clients.producer.RecordMetadata
import org.apache.kafka.common.TopicPartition
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.postgresql.ds.PGSimpleDataSource
import org.testcontainers.containers.PostgreSQLContainer
import java.io.PrintWriter
import java.math.BigDecimal
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.sql.Connection
import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.logging.Logger
import javax.sql.DataSource

class AssessmentServicePostgresTest {
    private lateinit var dataSource: DataSource
    private lateinit var service: AssessmentService

    @BeforeEach
    fun migrate() {
        val source = PGSimpleDataSource()
        source.setURL(POSTGRES.jdbcUrl)
        source.user = POSTGRES.username
        source.password = POSTGRES.password
        dataSource = source
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate()
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "truncate table assessment_outbox,assessment_audit,assessment_idempotency,transcript_documents,result_versions,marks,examinations,assessment_scheme_components,assessment_schemes"
            ).use { statement ->
                statement.executeUpdate()
            }
        }
        service = AssessmentService(dataSource)
    }

    @Test
    fun gatesPublicationAndPreservesCorrectionHistory() {
        val operator = operator(INSTITUTION, "MFA_RECENT")
        val scheme = service.createScheme(
            operator,
            AssessmentSchemeCommand(INSTITUTION, "Final", BigDecimal.valueOf(40), BigDecimal.valueOf(100), "setup"),
            "scheme-key-1"
        )
        val examination = service.createExamination(
            operator,
            ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup"),
            "exam-key-1"
        )
        service.recordMark(
            operator,
            MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.valueOf(85), "entry"),
            "mark-key-1"
        )
        assertThrows<AssessmentException> {
            service.publish(operator, INSTITUTION, examination, STUDENT, "publish-key-1", "publish attempt")
        }
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "REVIEWED", "review-key-1", "review")
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "MODERATED", "moderate-key-1", "moderate")
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "APPROVED", "approve-key-1", "approve")
        val first = service.publish(operator, INSTITUTION, examination, STUDENT, "publish-key-1", "publish")
        assertEquals("B", first.grade)
        assertEquals(
            first.resultId,
            service.publish(operator, INSTITUTION, examination, STUDENT, "publish-key-1", "publish retry").resultId
        )
        assertEnvelope("assessment.result.published", first.resultId)
        val authority = Authentication.build(
            "authority",
            listOf("assessment-authority"),
            mapOf("institution_id" to INSTITUTION.toString(), "mfa_assurance" to "MFA_RECENT")
        )
        val corrected = service.correctPublished(
            authority, INSTITUTION, first.resultId, BigDecimal.valueOf(95),
            "correction-key-1", "approved correction"
        )
        assertEquals("A", corrected.grade)
        assertEquals(2, corrected.version)
        assertNotEquals(first.resultId, corrected.resultId)
        assertEquals("B", service.getResult(operator, INSTITUTION, first.resultId, "history").grade)
        assertThrows<SQLException> {
            dataSource.connection.use { connection ->
                connection.prepareStatement("update result_versions set mark = 0 where result_id = ?").use { statement ->
                    statement.setObject(1, first.resultId)
                    statement.executeUpdate()
                }
            }
        }
        val producer = object : AssessmentEventProducer {
            override fun resultPublished(aggregateId: String, payload: String): RecordMetadata =
                RecordMetadata(TopicPartition("assessment.events.v1", 0), 0, 0, 0L, 0, 0)

            override fun resultCorrected(aggregateId: String, payload: String): RecordMetadata =
                RecordMetadata(TopicPartition("assessment.events.v1", 0), 0, 0, 0L, 0, 0)

            override fun transcriptGenerated(aggregateId: String, payload: String): RecordMetadata =
                RecordMetadata(TopicPartition("assessment.events.v1", 0), 0, 0, 0L, 0, 0)

            override fun deadLetter(aggregateId: String, payload: String): RecordMetadata =
                RecordMetadata(TopicPartition("assessment.events.v1.dlq", 0), 0, 0, 0L, 0, 0)
        }
        AssessmentOutboxPublisher(dataSource, producer).publishAvailable()
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "select count(*) from assessment_outbox where retry_status in ('RETRY_PENDING','DLQ')"
            ).use { statement ->
                statement.executeQuery().use { rows ->
                    assertTrue(rows.next())
                    assertEquals(0, rows.getInt(1))
                }
            }
        }
    }

    @Test
    fun acceptsSignedRealmRoleForSchemeCreationAndDeniesUnauthorizedRequests() {
        val issuer = "https://synthetic.example.test"
        val audience = "assessment-result-service"
        ApplicationContext.run(
            EmbeddedServer::class.java,
            mapOf(
                "micronaut.server.port" to -1,
                "datasources.default.url" to POSTGRES.jdbcUrl,
                "datasources.default.username" to POSTGRES.username,
                "datasources.default.password" to POSTGRES.password,
                "flyway.datasources.default.enabled" to false,
                "micronaut.security.token.jwt.claims-validators.issuer" to issuer,
                "micronaut.security.token.jwt.claims-validators.audience" to audience,
                "MICRONAUT_SECURITY_TOKEN_JWT_SIGNATURES_JWKS_KEYCLOAK_URL" to "http://127.0.0.1:9/test-jwks",
                "micronaut.security.token.jwt.signatures.secret.generator.secret" to
                    "synthetic-assessment-signing-key-with-at-least-thirty-two-bytes"
            )
        ).use { server ->
            HttpClient.newHttpClient().use { client ->
                assertEquals(401, createSchemeStatus(server, client, null))
                val generator = server.applicationContext.getBean(JwtTokenGenerator::class.java)
                assertEquals(
                    200,
                    createSchemeStatus(server, client, schemeToken(generator, issuer, audience, INSTITUTION, "institution-operator"))
                )
                assertEquals(
                    400,
                    createSchemeStatus(
                        server,
                        client,
                        schemeToken(generator, issuer, audience, INSTITUTION, "institution-operator"),
                        key = "synthetic-http-scheme-bad",
                        passMark = 120
                    )
                )
                assertEquals(
                    409,
                    createSchemeStatus(
                        server,
                        client,
                        schemeToken(generator, issuer, audience, INSTITUTION, "institution-operator"),
                        name = "Final-Different"
                    )
                )
                val missingResultRequest = HttpRequest.newBuilder(
                    server.uri.resolve("/api/v1/assessment/results/$INSTITUTION/${UUID.randomUUID()}")
                )
                    .header("Authorization", "Bearer ${schemeToken(generator, issuer, audience, INSTITUTION, "institution-operator")}")
                    .header("X-Access-Reason", "audit")
                    .GET()
                    .build()
                assertEquals(404, client.send(missingResultRequest, HttpResponse.BodyHandlers.discarding()).statusCode())
                assertEquals(
                    403,
                    createSchemeStatus(server, client, schemeToken(generator, issuer, audience, INSTITUTION, "student"))
                )
                assertEquals(
                    403,
                    createSchemeStatus(
                        server, client, schemeToken(generator, issuer, audience, OTHER_INSTITUTION, "institution-operator")
                    )
                )
            }
        }
    }

    private fun assertEnvelope(eventType: String, aggregateId: UUID) {
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "select event_type,payload::text from assessment_outbox where aggregate_id=?"
            ).use { statement ->
                statement.setObject(1, aggregateId)
                statement.executeQuery().use { resultSet ->
                    assertTrue(resultSet.next())
                    assertEquals(eventType, resultSet.getString(1))
                    val payload = resultSet.getString(2)
                    assertTrue(payload.contains("\"specversion\""))
                    assertTrue(payload.contains("\"1.0\""))
                    assertTrue(payload.contains("\"type\""))
                    assertTrue(payload.contains(eventType))
                    assertTrue(payload.contains("\"privacy\""))
                    assertFalse(payload.contains("operator"))
                }
            }
        }
    }

    @Test
    fun transcriptIsPrivateExpiringAndTenantScoped() {
        val operator = operator(INSTITUTION, "MFA_RECENT")
        val scheme = service.createScheme(
            operator,
            AssessmentSchemeCommand(INSTITUTION, "Final", BigDecimal.valueOf(40), BigDecimal.valueOf(100), "setup"),
            "scheme-key-2"
        )
        val examination = service.createExamination(
            operator,
            ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup"),
            "exam-key-2"
        )
        service.recordMark(
            operator,
            MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.valueOf(95), "entry"),
            "mark-key-2"
        )
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "REVIEWED", "review-key-2", "review")
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "MODERATED", "moderate-key-2", "moderate")
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "APPROVED", "approve-key-2", "approve")
        val correlationId = "00000000-0000-0000-0000-000000000030"
        val traceparent = "00-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa-bbbbbbbbbbbbbbbb-01"
        service.publish(
            operator, INSTITUTION, examination, STUDENT, "publish-key-2", "publish",
            correlationId, traceparent
        )
        val transcript = service.generateTranscript(
            operator, INSTITUTION, STUDENT, "transcript-key-1", "download", correlationId, traceparent
        )
        val published = mutableListOf<String>()
        val producer = object : AssessmentEventProducer {
            private fun acknowledge(topic: String, payload: String): RecordMetadata {
                published.add("$topic:$payload")
                return RecordMetadata(TopicPartition(topic, 0), 0, 0, 0L, 0, 0)
            }

            override fun resultPublished(aggregateId: String, payload: String): RecordMetadata =
                acknowledge("assessment.result.published.v1", payload)

            override fun resultCorrected(aggregateId: String, payload: String): RecordMetadata =
                acknowledge("assessment.result.corrected.v1", payload)

            override fun transcriptGenerated(aggregateId: String, payload: String): RecordMetadata =
                acknowledge("assessment.transcript.generated.v1", payload)

            override fun deadLetter(aggregateId: String, payload: String): RecordMetadata =
                acknowledge("assessment.events.v1.dlq", payload)
        }
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "insert into assessment_outbox(event_id,institution_id,aggregate_id,event_type,payload,created_at,published) " +
                    "values (?,?,?,?,?::jsonb,now(),false)"
            ).use { statement ->
                statement.setObject(1, UUID.randomUUID())
                statement.setObject(2, INSTITUTION)
                statement.setObject(3, transcript.resultVersionId)
                statement.setString(4, "assessment.result.published")
                statement.setString(5, "{}")
                statement.executeUpdate()
                statement.setObject(1, UUID.randomUUID())
                statement.setString(4, "assessment.result.corrected")
                statement.executeUpdate()
            }
        }
        AssessmentOutboxPublisher(dataSource, producer).publishAvailable()
        assertTrue(published.any { it.startsWith("assessment.transcript.generated.v1:") })
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "select published from assessment_outbox where event_type='assessment.transcript.generated'"
            ).use { statement ->
                statement.executeQuery().use { rows ->
                    assertTrue(rows.next())
                    assertTrue(rows.getBoolean(1))
                }
            }
        }
        assertThrows<AssessmentException> {
            service.generateTranscript(
                operator, INSTITUTION, STUDENT, "transcript-invalid-context", "download", correlationId, null
            )
        }
        assertEquals("private://transcripts/${transcript.transcriptId}", transcript.documentReference)
        assertEquals(
            transcript.transcriptId,
            service.getTranscript(operator, INSTITUTION, transcript.transcriptId, "download").transcriptId
        )
        assertEquals(
            transcript.transcriptId,
            service.generateTranscript(operator, INSTITUTION, STUDENT, "transcript-key-1", "download retry").transcriptId
        )
        assertEquals(
            transcript.transcriptId,
            service.generateTranscript(
                operator, INSTITUTION, STUDENT, "transcript-key-2", "download retry with a new key"
            ).transcriptId
        )
        assertEquals(
            transcript.transcriptId,
            service.generateTranscript(
                operator, INSTITUTION, STUDENT, "transcript-key-2", "download retry with transcript-key-2"
            ).transcriptId
        )
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "select count(*) from transcript_documents where institution_id=? and student_id=?"
            ).use { statement ->
                statement.setObject(1, INSTITUTION)
                statement.setObject(2, STUDENT)
                statement.executeQuery().use { rows ->
                    assertTrue(rows.next())
                    assertEquals(1, rows.getInt(1))
                }
            }
        }
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "select payload::text from assessment_outbox where aggregate_id=? and event_type=?"
            ).use { statement ->
                statement.setObject(1, transcript.transcriptId)
                statement.setString(2, "assessment.transcript.generated")
                statement.executeQuery().use { rows ->
                    assertTrue(rows.next())
                    val payload = rows.getString(1)
                    assertTrue(payload.contains(correlationId), payload)
                    assertTrue(payload.contains(traceparent), payload)
                    assertFalse(payload.contains("documentBytes"))
                }
            }
        }
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "select correlation_id,traceparent from assessment_audit where target_id=? and operation=?"
            ).use { statement ->
                statement.setObject(1, transcript.transcriptId)
                statement.setString(2, "assessment.transcript.generate")
                statement.executeQuery().use { rows ->
                    assertTrue(rows.next())
                    assertEquals(UUID.fromString(correlationId), rows.getObject(1, UUID::class.java))
                    assertEquals(traceparent, rows.getString(2))
                }
            }
        }
        assertThrows<AssessmentException> {
            service.getTranscript(operator, OTHER_INSTITUTION, transcript.transcriptId, "cross tenant")
        }
        dataSource.connection.use { connection ->
            connection.prepareStatement("update transcript_documents set expires_at=now() where transcript_id=?").use { statement ->
                statement.setObject(1, transcript.transcriptId)
                statement.executeUpdate()
            }
        }
        assertThrows<AssessmentException> {
            service.getTranscript(operator, INSTITUTION, transcript.transcriptId, "expired")
        }
    }

    @Test
    fun concurrentTranscriptGenerationCreatesOneArtifact() {
        val operator = operator(INSTITUTION, "MFA_RECENT")
        val scheme = service.createScheme(
            operator,
            AssessmentSchemeCommand(INSTITUTION, "Concurrent", BigDecimal.valueOf(40), BigDecimal.valueOf(100), "setup"),
            "scheme-concurrent"
        )
        val examination = service.createExamination(
            operator,
            ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup"),
            "exam-concurrent"
        )
        service.recordMark(
            operator,
            MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.valueOf(95), "entry"),
            "mark-concurrent"
        )
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "REVIEWED", "review-concurrent", "review")
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "MODERATED", "moderate-concurrent", "moderate")
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "APPROVED", "approve-concurrent", "approve")
        service.publish(operator, INSTITUTION, examination, STUDENT, "publish-concurrent", "publish")
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    "create function test_transcript_delay() returns trigger language plpgsql as $$ begin perform pg_sleep(0.2); return new; end $$"
                )
                statement.executeUpdate(
                    "create trigger test_transcript_delay before insert on transcript_documents for each row execute function test_transcript_delay()"
                )
            }
        }

        val callers = 8
        val ready = CountDownLatch(callers)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(callers)
        try {
            val futures = mutableListOf<Future<TranscriptView>>()
            for (index in 0 until callers) {
                val key = "transcript-concurrent-$index"
                futures.add(
                    executor.submit(
                        Callable {
                            ready.countDown()
                            start.await()
                            service.generateTranscript(operator, INSTITUTION, STUDENT, key, "download")
                        }
                    )
                )
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS))
            start.countDown()
            val first = futures[0].get()
            val second = futures[1].get()
            assertEquals(first.transcriptId, second.transcriptId)
        } finally {
            executor.shutdownNow()
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeUpdate("drop trigger if exists test_transcript_delay on transcript_documents")
                    statement.executeUpdate("drop function if exists test_transcript_delay()")
                }
            }
        }
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "select count(*) from transcript_documents where institution_id=? and student_id=?"
            ).use { statement ->
                statement.setObject(1, INSTITUTION)
                statement.setObject(2, STUDENT)
                statement.executeQuery().use { rows ->
                    assertTrue(rows.next())
                    assertEquals(1, rows.getInt(1))
                }
            }
        }
    }

    @Test
    fun transcriptInsertFailureFailsClosed() {
        val operator = operator(INSTITUTION, "MFA_RECENT")
        val scheme = service.createScheme(
            operator,
            AssessmentSchemeCommand(INSTITUTION, "Failure", BigDecimal.valueOf(40), BigDecimal.valueOf(100), "setup"),
            "scheme-failure"
        )
        val examination = service.createExamination(
            operator,
            ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup"),
            "exam-failure"
        )
        service.recordMark(
            operator,
            MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.valueOf(95), "entry"),
            "mark-failure"
        )
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "REVIEWED", "review-failure", "review")
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "MODERATED", "moderate-failure", "moderate")
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "APPROVED", "approve-failure", "approve")
        service.publish(operator, INSTITUTION, examination, STUDENT, "publish-failure", "publish")
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    "create function test_transcript_failure() returns trigger language plpgsql as $$ begin raise exception 'synthetic insert failure' using errcode = '22000'; end $$"
                )
                statement.executeUpdate(
                    "create trigger test_transcript_failure before insert on transcript_documents for each row execute function test_transcript_failure()"
                )
            }
        }
        try {
            val failure = assertThrows<AssessmentException> {
                service.generateTranscript(operator, INSTITUTION, STUDENT, "transcript-failure", "download")
            }
            assertEquals(AssessmentError.DATABASE_UNAVAILABLE, failure.error)
        } finally {
            dataSource.connection.use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeUpdate("drop trigger if exists test_transcript_failure on transcript_documents")
                    statement.executeUpdate("drop function if exists test_transcript_failure()")
                }
            }
        }
    }

    @Test
    fun retriesAreIdempotentAndInvalidTransitionsAreRejected() {
        val operator = operator(INSTITUTION, "MFA_RECENT")
        val schemeCommand = AssessmentSchemeCommand(
            INSTITUTION, "Final", BigDecimal.valueOf(40), BigDecimal.valueOf(100), "setup"
        )
        val scheme = service.createScheme(operator, schemeCommand, "scheme-key-3")
        assertEquals(scheme, service.createScheme(operator, schemeCommand, "scheme-key-3"))
        val examCommand = ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup")
        val examination = service.createExamination(operator, examCommand, "exam-key-3")
        assertThrows<AssessmentException> {
            service.recordMark(
                operator,
                MarkCommand(
                    INSTITUTION, examination, STUDENT, BigDecimal.valueOf(85), "entry",
                    mapOf("overall" to BigDecimal.valueOf(85))
                ),
                "overall-component-map"
            )
        }
        assertEquals(examination, service.createExamination(operator, examCommand, "exam-key-3"))
        val markCommand = MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.valueOf(85), "entry")
        val mark = service.recordMark(operator, markCommand, "mark-key-3")
        assertEquals(mark, service.recordMark(operator, markCommand, "mark-key-3"))
        assertThrows<AssessmentException> {
            service.advanceMark(operator, INSTITUTION, examination, STUDENT, "MODERATED", "bad-transition-1", "bad transition")
        }
        assertThrows<AssessmentException> {
            service.advanceMark(operator, INSTITUTION, examination, STUDENT, "UNKNOWN", "bad-state-1", "bad state")
        }
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "REVIEWED", "review-key-3", "review")
        assertEquals(mark, service.advanceMark(operator, INSTITUTION, examination, STUDENT, "REVIEWED", "review-key-3", "review retry"))
    }

    @Test
    fun weightedComponentsBecomeThePublishedMark() {
        val operator = operator(INSTITUTION, "MFA_RECENT")
        val scheme = service.createScheme(
            operator,
            AssessmentSchemeCommand(
                INSTITUTION,
                "Weighted",
                BigDecimal.valueOf(40),
                BigDecimal.valueOf(100),
                "setup",
                listOf(
                    ComponentWeight("written", BigDecimal.valueOf(60)),
                    ComponentWeight("oral", BigDecimal.valueOf(40))
                )
            ),
            "weighted-scheme-1"
        )
        val examination = service.createExamination(
            operator,
            ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup"),
            "weighted-exam-1"
        )
        assertThrows<AssessmentException> {
            service.recordMark(
                operator,
                MarkCommand(
                    INSTITUTION, examination, STUDENT, BigDecimal.ZERO, "entry",
                    mapOf("written" to BigDecimal.valueOf(90))
                ),
                "weighted-mark-missing"
            )
        }
        assertThrows<AssessmentException> {
            service.recordMark(
                operator,
                MarkCommand(
                    INSTITUTION, examination, STUDENT, BigDecimal.ZERO, "entry",
                    mapOf("written" to BigDecimal.valueOf(90), "oral" to BigDecimal.valueOf(101))
                ),
                "weighted-mark-range"
            )
        }
        assertThrows<AssessmentException> {
            service.recordMark(
                operator,
                MarkCommand(
                    INSTITUTION, examination, STUDENT, BigDecimal.ZERO, "entry",
                    mapOf("written" to BigDecimal.valueOf(90), "oral" to BigDecimal.valueOf(70), "extra" to BigDecimal.ONE)
                ),
                "weighted-mark-extra"
            )
        }
        service.recordMark(
            operator,
            MarkCommand(
                INSTITUTION, examination, STUDENT, BigDecimal.ZERO, "entry",
                mapOf("written" to BigDecimal.valueOf(90), "oral" to BigDecimal.valueOf(70))
            ),
            "weighted-mark-1"
        )
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "REVIEWED", "weighted-review-1", "review")
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "MODERATED", "weighted-moderate-1", "moderate")
        service.advanceMark(operator, INSTITUTION, examination, STUDENT, "APPROVED", "weighted-approve-1", "approve")
        val result = service.publish(operator, INSTITUTION, examination, STUDENT, "weighted-publish-1", "publish")
        assertEquals(BigDecimal.valueOf(82).setScale(2), result.mark)
        assertEquals("B", result.grade)
    }

    @Test
    fun invalidCommandsAndDatabaseFailuresFailClosed() {
        val operator = operator(INSTITUTION, "MFA_RECENT")
        assertThrows<AssessmentException> { service.createScheme(operator, null, "valid-key-1") }
        assertThrows<AssessmentException> {
            service.createScheme(operator, AssessmentSchemeCommand(null, "x", BigDecimal.ONE, BigDecimal.TEN, "r"), "valid-key-2")
        }
        assertThrows<AssessmentException> {
            service.createScheme(operator, AssessmentSchemeCommand(INSTITUTION, " ", BigDecimal.ONE, BigDecimal.TEN, "r"), "valid-key-3")
        }
        assertThrows<AssessmentException> {
            service.createScheme(operator, AssessmentSchemeCommand(INSTITUTION, "x", null, BigDecimal.TEN, "r"), "valid-key-4")
        }
        assertThrows<AssessmentException> {
            service.createScheme(operator, AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE, null, "r"), "valid-key-5")
        }
        assertThrows<AssessmentException> {
            service.createScheme(operator, AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE.negate(), BigDecimal.TEN, "r"), "valid-key-6")
        }
        assertThrows<AssessmentException> {
            service.createScheme(operator, AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.valueOf(11), BigDecimal.TEN, "r"), "valid-key-7")
        }
        assertThrows<AssessmentException> {
            service.createScheme(operator, AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE, BigDecimal.TEN, "r"), null)
        }
        assertThrows<AssessmentException> {
            service.createScheme(operator, AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE, BigDecimal.TEN, "r"), "short")
        }
        assertThrows<AssessmentException> { service.createExamination(operator, null, "valid-key-8") }
        assertThrows<AssessmentException> { service.recordMark(operator, null, "valid-key-9") }
        assertThrows<AssessmentException> {
            service.advanceMark(operator, null, UUID.randomUUID(), STUDENT, "REVIEWED", "valid-key-10", "reason")
        }
        assertThrows<AssessmentException> {
            service.publish(operator, null, UUID.randomUUID(), STUDENT, "valid-key-11", "reason")
        }
        assertThrows<AssessmentException> {
            service.correctPublished(operator, null, UUID.randomUUID(), BigDecimal.ONE, "valid-key-12", "reason")
        }
        assertThrows<AssessmentException> {
            service.generateTranscript(operator, null, STUDENT, "valid-key-13", "reason")
        }
        assertThrows<AssessmentException> { service.getTranscript(operator, null, UUID.randomUUID(), "reason") }
        assertThrows<AssessmentException> { service.getResult(operator, null, UUID.randomUUID(), "reason") }

        val failing = AssessmentService(FailingDataSource())
        val scheme = AssessmentSchemeCommand(INSTITUTION, "x", BigDecimal.ONE, BigDecimal.TEN, "reason")
        assertThrows<AssessmentException> { failing.createScheme(operator, scheme, "failure-key-1") }
        assertThrows<AssessmentException> {
            failing.createExamination(
                operator, ExaminationCommand(INSTITUTION, UUID.randomUUID(), COURSE, TERM, Instant.now(), "reason"), "failure-key-2"
            )
        }
        assertThrows<AssessmentException> {
            failing.recordMark(operator, MarkCommand(INSTITUTION, UUID.randomUUID(), STUDENT, BigDecimal.ONE, "reason"), "failure-key-3")
        }
        assertThrows<AssessmentException> {
            failing.publish(operator, INSTITUTION, UUID.randomUUID(), STUDENT, "failure-key-4", "reason")
        }
        assertThrows<AssessmentException> {
            failing.correctPublished(operator, INSTITUTION, UUID.randomUUID(), BigDecimal.ONE, "failure-key-5", "reason")
        }
        assertThrows<AssessmentException> {
            failing.generateTranscript(operator, INSTITUTION, STUDENT, "failure-key-6", "reason")
        }
        assertThrows<AssessmentException> { failing.getTranscript(operator, INSTITUTION, UUID.randomUUID(), "reason") }
        assertThrows<AssessmentException> { failing.getResult(operator, INSTITUTION, UUID.randomUUID(), "reason") }
    }

    @Test
    fun missingAggregatesAndConflictingRetriesFailClosed() {
        val operator = operator(INSTITUTION, "MFA_RECENT")
        val missingExam = UUID.randomUUID()
        val missingStudent = UUID.randomUUID()
        assertThrows<AssessmentException> {
            service.advanceMark(operator, INSTITUTION, missingExam, missingStudent, "REVIEWED", "missing-mark-1", "review")
        }
        assertThrows<AssessmentException> {
            service.publish(operator, INSTITUTION, missingExam, missingStudent, "missing-publish-1", "publish")
        }
        val staleMfa = operator(INSTITUTION, "MFA_STALE")
        assertThrows<AssessmentException> {
            service.publish(staleMfa, INSTITUTION, missingExam, missingStudent, "missing-publish-2", "publish")
        }
        assertThrows<AssessmentException> {
            service.generateTranscript(operator, INSTITUTION, missingStudent, "missing-transcript-1", "download")
        }
        assertThrows<AssessmentException> { service.getResult(operator, INSTITUTION, UUID.randomUUID(), "read") }
        assertThrows<AssessmentException> { service.getTranscript(operator, INSTITUTION, UUID.randomUUID(), "read") }

        val first = AssessmentSchemeCommand(INSTITUTION, "First", BigDecimal.ONE, BigDecimal.TEN, "setup")
        service.createScheme(operator, first, "conflict-key-1")
        assertThrows<AssessmentException> {
            service.createScheme(
                operator,
                AssessmentSchemeCommand(INSTITUTION, "Different", BigDecimal.ONE, BigDecimal.TEN, "setup"),
                "conflict-key-1"
            )
        }

        val scheme = service.createScheme(
            operator,
            AssessmentSchemeCommand(INSTITUTION, "Second", BigDecimal.ONE, BigDecimal.TEN, "setup"),
            "missing-scheme-1"
        )
        assertThrows<AssessmentException> {
            service.createExamination(
                operator,
                ExaminationCommand(INSTITUTION, UUID.randomUUID(), COURSE, TERM, Instant.now(), "setup"),
                "unknown-scheme-1"
            )
        }
        val examination = service.createExamination(
            operator,
            ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup"),
            "exam-missing-1"
        )
        assertThrows<AssessmentException> {
            service.recordMark(
                operator,
                MarkCommand(INSTITUTION, UUID.randomUUID(), STUDENT, BigDecimal.ONE, "entry"),
                "unknown-exam-1"
            )
        }
        service.recordMark(
            operator,
            MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.ONE, "entry"),
            "mark-missing-1"
        )
        assertThrows<AssessmentException> {
            service.correctPublished(operator, INSTITUTION, UUID.randomUUID(), BigDecimal.ONE, "correction-missing-1", "correction")
        }
    }

    @Test
    fun poisonedOutboxRetriesThenMovesToDlq() {
        val eventId = UUID.randomUUID()
        val aggregateId = UUID.randomUUID()
        val dlq = mutableListOf<String>()
        val producer = object : AssessmentEventProducer {
            override fun resultPublished(aggregateId: String, payload: String): RecordMetadata {
                throw IllegalStateException("synthetic broker outage")
            }

            override fun resultCorrected(aggregateId: String, payload: String): RecordMetadata {
                throw IllegalStateException("synthetic broker outage")
            }

            override fun transcriptGenerated(aggregateId: String, payload: String): RecordMetadata {
                throw IllegalStateException("synthetic broker outage")
            }

            override fun deadLetter(aggregateId: String, payload: String): RecordMetadata {
                dlq.add(aggregateId)
                return RecordMetadata(TopicPartition("assessment.events.v1.dlq", 0), 0, 0, 0L, 0, 0)
            }
        }
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "insert into assessment_outbox(event_id,institution_id,aggregate_id,event_type,payload,created_at,published) " +
                    "values (?,?,?,?,?::jsonb,now(),false)"
            ).use { statement ->
                statement.setObject(1, eventId)
                statement.setObject(2, INSTITUTION)
                statement.setObject(3, aggregateId)
                statement.setString(4, "assessment.result.published")
                statement.setString(5, "{}")
                statement.executeUpdate()
            }
        }
        val publisher = AssessmentOutboxPublisher(dataSource, producer)
        for (attempt in 0 until 3) {
            publisher.publishAvailable()
            dataSource.connection.use { connection ->
                connection.prepareStatement(
                    "update assessment_outbox set available_at=now()-interval '1 second' where event_id=?"
                ).use { statement ->
                    statement.setObject(1, eventId)
                    statement.executeUpdate()
                }
            }
        }
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "select attempts,retry_status,published from assessment_outbox where event_id=?"
            ).use { statement ->
                statement.setObject(1, eventId)
                statement.executeQuery().use { rows ->
                    assertTrue(rows.next())
                    assertEquals(3, rows.getInt(1))
                    assertEquals("DLQ", rows.getString(2))
                    assertFalse(rows.getBoolean(3))
                }
            }
        }
        assertEquals(listOf(aggregateId.toString()), dlq)
    }

    @Test
    fun concurrentPublishAndAdvanceMarkSerializeWithPublicationBlocked() {
        val operator = operator(INSTITUTION, "MFA_RECENT")
        val scheme = service.createScheme(
            operator,
            AssessmentSchemeCommand(INSTITUTION, "Concurrency", BigDecimal.valueOf(40), BigDecimal.valueOf(100), "setup"),
            "scheme-concurrency-1"
        )
        val examination = service.createExamination(
            operator,
            ExaminationCommand(INSTITUTION, scheme, COURSE, TERM, Instant.now(), "setup"),
            "exam-concurrency-1"
        )
        service.recordMark(
            operator,
            MarkCommand(INSTITUTION, examination, STUDENT, BigDecimal.valueOf(88), "entry"),
            "mark-concurrency-1"
        )

        val callers = 6
        val advanceReady = CountDownLatch(callers)
        val advanceStart = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(callers)
        try {
            val advanceFutures = (0 until callers).map { index ->
                executor.submit(
                    Callable {
                        advanceReady.countDown()
                        advanceStart.await()
                        runCatching {
                            service.advanceMark(
                                operator, INSTITUTION, examination, STUDENT,
                                "REVIEWED", "advance-concurrent-$index", "review"
                            )
                        }
                    }
                )
            }
            assertTrue(advanceReady.await(10, TimeUnit.SECONDS))
            advanceStart.countDown()
            val advanceResults = advanceFutures.map { it.get() }
            assertEquals(1, advanceResults.count { it.isSuccess })
            advanceResults.filter { it.isFailure }.forEach { result ->
                val error = (result.exceptionOrNull() as AssessmentException).error
                assertEquals(AssessmentError.PUBLICATION_BLOCKED, error)
            }

            service.advanceMark(operator, INSTITUTION, examination, STUDENT, "MODERATED", "moderate-concurrency-1", "moderate")
            service.advanceMark(operator, INSTITUTION, examination, STUDENT, "APPROVED", "approve-concurrency-1", "approve")

            val publishReady = CountDownLatch(callers)
            val publishStart = CountDownLatch(1)
            val publishFutures = (0 until callers).map { index ->
                executor.submit(
                    Callable {
                        publishReady.countDown()
                        publishStart.await()
                        runCatching {
                            service.publish(
                                operator, INSTITUTION, examination, STUDENT,
                                "publish-concurrent-$index", "publish"
                            )
                        }
                    }
                )
            }
            assertTrue(publishReady.await(10, TimeUnit.SECONDS))
            publishStart.countDown()
            val publishResults = publishFutures.map { it.get() }
            assertEquals(1, publishResults.count { it.isSuccess })
            publishResults.filter { it.isFailure }.forEach { result ->
                val error = (result.exceptionOrNull() as AssessmentException).error
                assertEquals(AssessmentError.PUBLICATION_BLOCKED, error)
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private class FailingDataSource : DataSource {
        override fun getConnection(): Connection = throw SQLException("synthetic database outage")

        override fun getConnection(username: String?, password: String?): Connection =
            throw SQLException("synthetic database outage")

        override fun getLogWriter(): PrintWriter? = null

        override fun setLogWriter(out: PrintWriter?) {}

        override fun setLoginTimeout(seconds: Int) {}

        override fun getLoginTimeout(): Int = 0

        override fun getParentLogger(): Logger = Logger.getGlobal()

        override fun <T> unwrap(iface: Class<T>): T = throw SQLException("unsupported")

        override fun isWrapperFor(iface: Class<*>): Boolean = false
    }

    companion object {
        private val POSTGRES = PostgreSQLContainer("postgres:16-alpine")
        private val INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000001")
        private val OTHER_INSTITUTION = UUID.fromString("00000000-0000-0000-0000-000000000002")
        private val COURSE = UUID.fromString("00000000-0000-0000-0000-000000000011")
        private val TERM = UUID.fromString("00000000-0000-0000-0000-000000000012")
        private val STUDENT = UUID.fromString("00000000-0000-0000-0000-000000000013")

        @BeforeAll
        @JvmStatic
        fun startDatabase() {
            POSTGRES.start()
        }

        @AfterAll
        @JvmStatic
        fun stopDatabase() {
            POSTGRES.stop()
        }

        private fun schemeToken(
            generator: JwtTokenGenerator,
            issuer: String,
            audience: String,
            institution: UUID,
            role: String
        ): String = generator.generateToken(
            mapOf(
                "iss" to issuer,
                "aud" to audience,
                "sub" to "synthetic-assessment-user",
                "exp" to Instant.now().plusSeconds(120).epochSecond,
                "institution_id" to institution.toString(),
                "realm_access" to mapOf("roles" to listOf(role))
            )
        ).orElseThrow()

        private fun createSchemeStatus(
            server: EmbeddedServer,
            client: HttpClient,
            token: String?,
            key: String = "synthetic-http-scheme",
            name: String = "Final",
            passMark: Int = 40
        ): Int {
            val request = HttpRequest.newBuilder(server.uri.resolve("/api/v1/assessment/schemes"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", key)
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        """
                        {"institutionId":"$INSTITUTION","name":"$name","passMark":$passMark,"maxMark":100,"reason":"setup"}
                        """.trimIndent()
                    )
                )
            if (token != null) {
                request.header("Authorization", "Bearer $token")
            }
            return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
        }

        private fun operator(institution: UUID, mfa: String): Authentication = Authentication.build(
            "operator",
            listOf("institution-operator"),
            mapOf("institution_id" to institution.toString(), "mfa_assurance" to mfa)
        )
    }
}
