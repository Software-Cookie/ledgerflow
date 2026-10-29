package com.ledgerflow.payment.application;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

/**
 * Storage for the Idempotency-Key protocol (see docs/adr/ADR-006):
 * <ol>
 *   <li>first request with a key: insert IN_PROGRESS + request hash, then run the request</li>
 *   <li>same key, same hash, COMPLETED: replay the stored response (no second charge)</li>
 *   <li>same key, different hash: 422 - the client reused a key for a different request</li>
 *   <li>same key while still IN_PROGRESS: 409 - a concurrent duplicate</li>
 * </ol>
 */
@Service
public class IdempotencyStore {

    public sealed interface Begin {
        record Started() implements Begin {
        }

        record Replay(int status, String body, String contentType) implements Begin {
        }

        record InProgress() implements Begin {
        }

        record Mismatch() implements Begin {
        }
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public IdempotencyStore(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Transactional
    public Begin begin(String key, String requestHash) {
        int inserted = jdbc.update("""
                INSERT INTO idempotency_record (idem_key, request_hash, status, created_at) VALUES (?, ?, 'IN_PROGRESS', ?)
                ON CONFLICT (idem_key) DO NOTHING""", key, requestHash, Timestamp.from(clock.instant()));
        if (inserted == 1) {
            return new Begin.Started();
        }
        List<Begin> existing = jdbc.query("SELECT request_hash, status, response_status, response_body, content_type FROM idempotency_record WHERE idem_key = ?",
                (rs, i) -> {
                    if (!rs.getString("request_hash").equals(requestHash)) {
                        return new Begin.Mismatch();
                    }
                    if ("IN_PROGRESS".equals(rs.getString("status"))) {
                        return new Begin.InProgress();
                    }
                    return new Begin.Replay(rs.getInt("response_status"), rs.getString("response_body"), rs.getString("content_type"));
                }, key);
        // the row can only disappear if the first request failed with 5xx in between: treat as in progress
        return existing.isEmpty() ? new Begin.InProgress() : existing.get(0);
    }

    @Transactional
    public void complete(String key, int status, String body, String contentType) {
        jdbc.update("UPDATE idempotency_record SET status = 'COMPLETED', response_status = ?, response_body = ?, content_type = ? WHERE idem_key = ?",
                status, body, contentType, key);
    }

    /** Server error: forget the key so the client can retry the same request. */
    @Transactional
    public void abandon(String key) {
        jdbc.update("DELETE FROM idempotency_record WHERE idem_key = ? AND status = 'IN_PROGRESS'", key);
    }

    @Scheduled(fixedDelayString = "PT1H")
    public int expire() {
        return jdbc.update("DELETE FROM idempotency_record WHERE created_at < ?",
                Timestamp.from(clock.instant().minus(Duration.ofHours(24))));
    }
}
