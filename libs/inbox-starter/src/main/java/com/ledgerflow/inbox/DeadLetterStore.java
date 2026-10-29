package com.ledgerflow.inbox;

import com.fasterxml.jackson.core.type.TypeReference;
import com.ledgerflow.events.EventHeaders;
import com.ledgerflow.events.EventJson;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Persists DLQ messages so operators can inspect them and replay them after fixing the cause. */
public class DeadLetterStore {

    public record DeadLetter(long id, String consumer, String eventId, String eventType, String originalTopic,
                             String key, String payload, Map<String, String> headers, String error, int attempts,
                             Instant failedAt, Instant replayedAt, int replayCount) {
    }

    private static final TypeReference<Map<String, String>> MAP = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final RetryRouter router;
    private final String consumer;
    private final Clock clock;
    private volatile long cachedAt;
    private volatile long openCount;

    public DeadLetterStore(JdbcTemplate jdbc, RetryRouter router, String consumer, Clock clock, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.router = router;
        this.consumer = consumer;
        this.clock = clock;
        Gauge.builder("ledgerflow.dlq.size", this, DeadLetterStore::openCountCached).tag("consumer", consumer)
                .description("Dead letters not yet replayed").register(meters);
    }

    /** Called by the DLQ topic listener. Idempotent on (partition, offset). */
    public void store(ConsumerRecord<String, String> record) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (Header h : record.headers()) {
            headers.put(h.key(), new String(h.value(), StandardCharsets.UTF_8));
        }
        jdbc.update("""
                        INSERT INTO dead_letter (consumer, event_id, event_type, original_topic, record_key, payload, headers,
                                                 error, attempts, dlq_partition, dlq_offset, failed_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (consumer, dlq_partition, dlq_offset) DO NOTHING""",
                consumer, headers.get(EventHeaders.EVENT_ID), headers.get(EventHeaders.EVENT_TYPE),
                headers.getOrDefault(EventHeaders.ORIGINAL_TOPIC, "unknown"), record.key(), record.value(),
                EventJson.write(headers), headers.get(EventHeaders.LAST_ERROR),
                parseInt(headers.get(EventHeaders.ATTEMPT)), record.partition(), record.offset(),
                Timestamp.from(clock.instant()));
        cachedAt = 0;
    }

    public List<DeadLetter> list(boolean includeReplayed, int limit) {
        String where = includeReplayed ? "" : " AND replayed_at IS NULL";
        return jdbc.query("SELECT * FROM dead_letter WHERE consumer = ?" + where + " ORDER BY id DESC LIMIT ?",
                mapper(), consumer, limit);
    }

    public Optional<DeadLetter> find(long id) {
        return jdbc.query("SELECT * FROM dead_letter WHERE consumer = ? AND id = ?", mapper(), consumer, id).stream().findFirst();
    }

    /** Sends the message back through retry level 1. Consumers are idempotent, so replaying twice is harmless. */
    public Optional<DeadLetter> replay(long id) {
        Optional<DeadLetter> found = find(id);
        found.ifPresent(dl -> {
            List<Header> headers = new ArrayList<>();
            dl.headers().forEach((k, v) -> headers.add(new RecordHeader(k, v.getBytes(StandardCharsets.UTF_8))));
            router.replay(dl.originalTopic(), dl.key(), dl.payload(), headers);
            jdbc.update("UPDATE dead_letter SET replayed_at = ?, replay_count = replay_count + 1 WHERE id = ?",
                    Timestamp.from(clock.instant()), id);
            cachedAt = 0;
        });
        return found.flatMap(dl -> find(id));
    }

    public long openCount() {
        Long n = jdbc.queryForObject("SELECT count(*) FROM dead_letter WHERE consumer = ? AND replayed_at IS NULL",
                Long.class, consumer);
        return n == null ? 0 : n;
    }

    private double openCountCached() {
        long now = clock.millis();
        if (now - cachedAt > 5_000) {
            try {
                openCount = openCount();
            } catch (RuntimeException ignored) {
                // keep last value
            }
            cachedAt = now;
        }
        return openCount;
    }

    private RowMapper<DeadLetter> mapper() {
        return (rs, i) -> {
            Timestamp replayed = rs.getTimestamp("replayed_at");
            Map<String, String> headers;
            try {
                headers = EventJson.mapper().readValue(rs.getString("headers"), MAP);
            } catch (Exception e) {
                headers = Map.of();
            }
            return new DeadLetter(rs.getLong("id"), rs.getString("consumer"), rs.getString("event_id"),
                    rs.getString("event_type"), rs.getString("original_topic"), rs.getString("record_key"),
                    rs.getString("payload"), headers, rs.getString("error"), rs.getInt("attempts"),
                    rs.getTimestamp("failed_at").toInstant(), replayed == null ? null : replayed.toInstant(),
                    rs.getInt("replay_count"));
        };
    }

    private static int parseInt(String s) {
        try {
            return s == null ? 0 : Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
