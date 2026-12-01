package com.subhrodip.placementportal.access;

import io.micronaut.security.authentication.Authentication;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.UUID;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class AuditSearchServiceTest {
    @Test
    void rejectsNonW3cTraceparentBeforeAuthorizationOrPersistence() {
        AuditSearchService service = new AuditSearchService(null, null);
        Authentication authentication = Authentication.build("subject-123", List.of(), Map.of());

        InstitutionService.InvalidRequestException exception = assertThrows(
                InstitutionService.InvalidRequestException.class,
                () -> service.search(authentication, 25, null,
                        "2026-01-01T00:00:00Z", "2026-01-02T00:00:00Z", null, null,
                        null, null, null,
                        "01-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
                        null, null, "audit review", null, null));

        assertEquals(PlatformError.INVALID_REQUEST, exception.error());
    }

    private static final Authentication ADMIN = Authentication.build("synthetic-admin", List.of("platform-super-admin"),
            Map.of("iss", "synthetic-issuer", "mfa_assurance", "MFA_RECENT", "mfa_assurance_source", "synthetic"));
    private static final String FROM = "2026-01-01T00:00:00Z";
    private static final String TO = "2026-01-02T00:00:00Z";

    @Test
    void rejectsMalformedFiltersBeforeOpeningDatabase() {
        AuditSearchService service = service(new AuditJdbcFixture());
        for (int limit : List.of(0, 101)) {
            assertInvalid(service, limit, null, FROM, TO, null, null, null, null, null, null,
                    PlatformError.PAGINATION_INVALID);
        }
        for (String from : new String[]{null, "", "bad", TO, "2025-01-01T00:00:00Z"}) {
            assertInvalid(service, 25, null, from, TO, null, null, null, null, null, null, PlatformError.INVALID_REQUEST);
        }
        for (String issuer : List.of(" ", "x".repeat(501))) {
            assertInvalid(service, 25, null, FROM, TO, issuer, null, null, null, null, null, PlatformError.INVALID_REQUEST);
        }
        assertInvalid(service, 25, null, FROM, TO, null, " ", null, null, null, null, PlatformError.INVALID_REQUEST);
        assertInvalid(service, 25, null, FROM, TO, null, null, "x".repeat(201), null, null, null, PlatformError.INVALID_REQUEST);
        assertInvalid(service, 25, null, FROM, TO, null, null, null, "UNKNOWN", null, null, PlatformError.INVALID_REQUEST);
        assertInvalid(service, 25, null, FROM, TO, null, null, null, null, null, "UNKNOWN", PlatformError.INVALID_REQUEST);
        assertInvalid(service, 25, null, FROM, TO, null, null, null, null, null, "INSTITUTION", PlatformError.INVALID_REQUEST);
        assertInvalid(service, 25, null, FROM, TO, null, null, null, null, UUID.randomUUID(), null, PlatformError.INVALID_REQUEST);
        for (String cursor : List.of("%", encode("bad"), encode("bad|bad"), encode(FROM + "|bad"))) {
            assertInvalid(service, 25, cursor, FROM, TO, null, null, null, null, null, null, PlatformError.INVALID_CURSOR);
        }
    }

    @Test
    void pagesWithStableCursorAndBindsAllFiltersAndAuditContext() {
        AuditJdbcFixture jdbc = new AuditJdbcFixture();
        UUID firstId = UUID.randomUUID();
        UUID institution = UUID.randomUUID();
        UUID correlation = UUID.randomUUID();
        jdbc.queries.add(List.of(row(firstId, "subject"), row(UUID.randomUUID(), null)));
        AuditPage page = service(jdbc).search(ADMIN, 1, encode(TO + "|" + firstId), FROM, TO,
                "issuer", "subject", "audit.search", "DENIED", correlation,
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", institution, "INSTITUTION",
                "synthetic review", correlation, null);
        assertTrue(page.hasNext());
        assertEquals(1, page.items().size());
        assertEquals(encode(FROM + "|" + firstId), page.nextCursor());
        assertTrue(jdbc.sql.get(0).contains("audit_id < ?"));
        assertEquals(2, jdbc.bindings.get(0).get(14));
        assertEquals(institution, jdbc.bindings.get(0).get(9));
        assertEquals(correlation, jdbc.bindings.get(1).get(6));
        assertEquals("synthetic review", jdbc.bindings.get(1).get(5));
    }

    @Test
    void emptyAndLegacyRowsHaveNoNextPageAndDefaultToGlobalScope() {
        for (List<Map<String, Object>> rows : List.of(List.<Map<String, Object>>of(), List.of(row(UUID.randomUUID(), null)))) {
            AuditJdbcFixture jdbc = new AuditJdbcFixture();
            jdbc.queries.add(rows);
            AuditPage page = service(jdbc).search(ADMIN, 100, " ", FROM, TO, null, null, null, "SUCCESS", null,
                    null, null, "GLOBAL_PROVIDER", "synthetic review", null, null);
            assertFalse(page.hasNext());
            assertNull(page.nextCursor());
            if (!rows.isEmpty()) assertEquals("legacy-subject", page.items().get(0).actorSubject());
            assertEquals("GLOBAL_PROVIDER", jdbc.bindings.get(0).get(4));
        }
    }

    @Test
    void denialAuditAndDatabaseFailuresAreGoverned() {
        AuditJdbcFixture jdbc = new AuditJdbcFixture();
        AuditSearchService service = service(jdbc);
        service.recordDenied(ADMIN, "synthetic review", null, null);
        assertTrue(jdbc.sql.get(0).contains("'DENIED'"));
        assertEquals("synthetic-issuer", jdbc.bindings.get(0).get(3));
        jdbc.fail = true;
        assertEquals(PlatformError.DATABASE_UNAVAILABLE, assertThrows(PlatformException.class,
                () -> service.recordDenied(ADMIN, "synthetic review", null, null)).error());
        assertEquals(PlatformError.DATABASE_UNAVAILABLE, assertThrows(PlatformException.class,
                () -> service.search(ADMIN, 1, null, FROM, TO, null, null, null, null, null, null, null,
                        null, "synthetic review", null, null)).error());
    }

    private static AuditSearchService service(AuditJdbcFixture jdbc) {
        return new AuditSearchService(jdbc.dataSource(), new AuthorizationService(null, "synthetic") {
            @Override
            public void requireGlobalRead(Authentication authentication, String reason) {
            }

            @Override
            public Principal principal(Authentication authentication) {
                return new Principal("synthetic-issuer", "synthetic-admin", true, true);
            }
        });
    }

    private static void assertInvalid(AuditSearchService service, int limit, String cursor, String from, String to,
                                      String issuer, String subject, String action, String outcome, UUID institution,
                                      String scope, PlatformError error) {
        assertEquals(error, assertThrows(InstitutionService.InvalidRequestException.class,
                () -> service.search(ADMIN, limit, cursor, from, to, issuer, subject, action, outcome,
                        null, null, institution, scope, "synthetic review", null, null)).error());
    }

    private static Map<String, Object> row(UUID id, String subject) {
        Map<String, Object> row = new HashMap<>();
        row.put("audit_id", id);
        row.put("actor_issuer", "issuer");
        row.put("actor_subject", subject);
        row.put("actor_id", "legacy-subject");
        row.put("created_at", Timestamp.from(Instant.parse(FROM)));
        return row;
    }

    private static String encode(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
