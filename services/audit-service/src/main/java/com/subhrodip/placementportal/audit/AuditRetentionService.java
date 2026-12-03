package com.subhrodip.placementportal.audit;

import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

/** Records bounded retention decisions without deleting append-only audit evidence. */
@Singleton
public final class AuditRetentionService {
    private static final String HOLD_DECISION = "RETAIN_HELD";
    private static final String APPEND_ONLY_DECISION = "RETAIN_APPEND_ONLY";
    private static final String HOLD_REASON = "active legal or operational hold";
    private final DataSource dataSource;
    private final Clock clock;

    public AuditRetentionService(DataSource dataSource) {
        this(dataSource, Clock.systemUTC());
    }

    AuditRetentionService(DataSource dataSource, Clock clock) {
        this.dataSource = dataSource;
        this.clock = clock;
    }

    /** Evaluates old events for one institution and durably records their preservation decision. */
    public int evaluate(UUID institutionId, Instant cutoff, int limit) {
        if (institutionId == null || cutoff == null || limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("bounded retention evaluation is required");
        }
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            int decisions = 0;
            try (PreparedStatement candidates = connection.prepareStatement("""
                    select e.event_id, h.hold_id
                    from audit_events e
                    left join privacy_holds h on h.institution_id = e.institution_id
                      and h.subject_ref = e.target_id::text and h.status = 'ACTIVE'
                    where e.institution_id = ? and e.occurred_at <= ?
                    order by e.occurred_at, e.event_id
                    limit ?
                    """)) {
                candidates.setObject(1, institutionId);
                candidates.setTimestamp(2, Timestamp.from(cutoff));
                candidates.setInt(3, limit);
                try (ResultSet rows = candidates.executeQuery()) {
                    while (rows.next()) {
                        UUID eventId = rows.getObject("event_id", UUID.class);
                        UUID holdId = rows.getObject("hold_id", UUID.class);
                        String decision = holdId == null ? APPEND_ONLY_DECISION : HOLD_DECISION;
                        try (PreparedStatement insert = connection.prepareStatement("""
                                insert into audit_retention_decisions(decision_id, event_id, institution_id, hold_id,
                                  decision, reason_hash, evaluated_at)
                                values (?, ?, ?, ?, ?, ?, ?)
                                on conflict (event_id, decision) do nothing
                                """)) {
                            insert.setObject(1, UUID.randomUUID());
                            insert.setObject(2, eventId);
                            insert.setObject(3, institutionId);
                            insert.setObject(4, holdId);
                            insert.setString(5, decision);
                            insert.setString(6, digest(holdId == null ? "append-only audit evidence" : HOLD_REASON));
                            insert.setTimestamp(7, Timestamp.from(clock.instant()));
                            decisions += insert.executeUpdate();
                        }
                    }
                }
            }
            connection.commit();
            return decisions;
        } catch (SQLException failure) {
            throw new AuditIngestionService.AuditIngestionException("audit retention storage is unavailable", failure);
        }
    }

    /** Scheduled worker entry point; retention is preservation-only for append-only audit history. */
    @Scheduled(fixedDelay = "${placementportal.audit.retention.poll-interval:1h}")
    void scheduledSweep() {
        Instant cutoff = clock.instant().minus(Duration.ofDays(180));
        try (Connection connection = dataSource.getConnection();
             PreparedStatement institutions = connection.prepareStatement("select distinct institution_id from audit_events")) {
            try (ResultSet rows = institutions.executeQuery()) {
                while (rows.next()) evaluate(rows.getObject(1, UUID.class), cutoff, 1000);
            }
        } catch (SQLException failure) {
            throw new AuditIngestionService.AuditIngestionException("audit retention storage is unavailable", failure);
        }
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
