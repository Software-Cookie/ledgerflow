package com.ledgerflow.outbox;

import com.fasterxml.jackson.core.type.TypeReference;
import com.ledgerflow.events.EventHeaders;
import com.ledgerflow.events.EventJson;
import com.ledgerflow.observability.CrashPoints;
import com.ledgerflow.observability.TraceContext;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.opentelemetry.context.Scope;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Publishes unsent outbox rows to Kafka.
 *
 * <p><b>Ordering.</b> Only one relay per database is active at a time (Postgres advisory lock taken inside the
 * batch transaction), and rows are sent in {@code id} order with the aggregate id as Kafka key. Together with the
 * idempotent producer ({@code enable.idempotence=true}, which preserves order even on internal retries) every
 * aggregate's events arrive in the order they were committed. If a send fails, nothing after it is marked as
 * sent, so the next run resumes from the failed row.</p>
 *
 * <p><b>Delivery.</b> A row is marked sent only after the broker acknowledged it ({@code acks=all}). If the
 * process dies between the ack and the update, the row is published again: at-least-once. Consumers dedupe.</p>
 */
public class OutboxRelay implements SmartLifecycle {

    public static final String CRASH_AFTER_PUBLISH = "outbox.after-publish-before-mark";

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final TypeReference<Map<String, String>> HEADERS = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final TransactionTemplate tx;
    private final KafkaTemplate<String, String> kafka;
    private final OutboxProperties.Relay config;
    private final Clock clock;
    private final Semaphore wakeUp = new Semaphore(0);
    private final Counter published;
    private final Counter failures;
    private final Timer batchTimer;

    private volatile boolean running;
    private Thread worker;
    private long lastCleanup;

    public OutboxRelay(JdbcTemplate jdbc, TransactionTemplate tx, KafkaTemplate<String, String> kafka,
                       OutboxProperties properties, MeterRegistry meters, Clock clock) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.tx = tx;
        this.kafka = kafka;
        this.config = properties.getRelay();
        this.clock = clock;
        this.published = Counter.builder("ledgerflow.outbox.published").description("Events published by the relay").register(meters);
        this.failures = Counter.builder("ledgerflow.outbox.publish.failures").description("Failed publish attempts").register(meters);
        this.batchTimer = Timer.builder("ledgerflow.outbox.batch").description("Relay batch duration").register(meters);
    }

    /** Publishes one batch. Returns the number of events published (0 if another relay holds the lock). */
    public int relayOnce() {
        Integer count = batchTimer.record(() -> tx.execute(status -> {
            Boolean leader = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean.class, config.getLockKey());
            if (!Boolean.TRUE.equals(leader)) {
                return 0;
            }
            List<Row> rows = jdbc.query("""
                            SELECT id, event_id, aggregate_id, event_type, schema_version, topic, envelope, headers
                            FROM outbox_event WHERE sent_at IS NULL ORDER BY id LIMIT ?""",
                    (rs, i) -> new Row(rs.getLong("id"), rs.getString("event_id"), rs.getString("aggregate_id"),
                            rs.getString("event_type"), rs.getInt("schema_version"), rs.getString("topic"),
                            rs.getString("envelope"), rs.getString("headers")),
                    config.getBatchSize());
            if (rows.isEmpty()) {
                return 0;
            }

            // Pipeline the sends (fast), then wait for acks strictly in order.
            // Stop pipelining as soon as a send has visibly failed, so nothing behind it overtakes it.
            List<CompletableFuture<SendResult<String, String>>> futures = new ArrayList<>(rows.size());
            for (Row row : rows) {
                CompletableFuture<SendResult<String, String>> future = send(row);
                futures.add(future);
                if (future.isCompletedExceptionally()) {
                    break;
                }
            }
            List<Long> sentIds = new ArrayList<>(rows.size());
            Row failed = null;
            Exception failure = null;
            for (int i = 0; i < futures.size(); i++) {
                try {
                    futures.get(i).get(config.getSendTimeout().toMillis(), TimeUnit.MILLISECONDS);
                    sentIds.add(rows.get(i).id());
                } catch (Exception e) {
                    failed = rows.get(i);
                    failure = e;
                    break;
                }
            }

            CrashPoints.hit(CRASH_AFTER_PUBLISH);

            Timestamp now = Timestamp.from(clock.instant());
            if (!sentIds.isEmpty()) {
                named.update("UPDATE outbox_event SET sent_at = :now, attempts = attempts + 1 WHERE id IN (:ids)",
                        new MapSqlParameterSource("now", now).addValue("ids", sentIds));
                published.increment(sentIds.size());
            }
            if (failed != null) {
                failures.increment();
                String message = rootMessage(failure);
                log.warn("Outbox publish failed for event {} ({}), will retry: {}", failed.eventId(), failed.eventType(), message);
                jdbc.update("UPDATE outbox_event SET attempts = attempts + 1, last_error = ? WHERE id = ?",
                        truncate(message, 2000), failed.id());
            }
            return sentIds.size();
        }));
        return count == null ? 0 : count;
    }

    private CompletableFuture<SendResult<String, String>> send(Row row) {
        Map<String, String> headers = readHeaders(row.headers());
        // Re-activate the trace context captured when the business transaction ran, so the Kafka publish span
        // (created by the OTel agent) is a child of the original request's trace.
        try (Scope ignored = TraceContext.restore(headers)) {
            ProducerRecord<String, String> record = new ProducerRecord<>(row.topic(), row.aggregateId(), row.envelope());
            headers.forEach((k, v) -> record.headers().add(k, v.getBytes(StandardCharsets.UTF_8)));
            record.headers().add(EventHeaders.EVENT_ID, bytes(row.eventId()));
            record.headers().add(EventHeaders.EVENT_TYPE, bytes(row.eventType()));
            record.headers().add(EventHeaders.SCHEMA_VERSION, bytes(Integer.toString(row.schemaVersion())));
            return kafka.send(record);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** Deletes sent rows older than the retention period. Returns rows deleted. */
    public int cleanup() {
        Timestamp cutoff = Timestamp.from(clock.instant().minus(config.getRetention()));
        return jdbc.update("DELETE FROM outbox_event WHERE sent_at IS NOT NULL AND sent_at < ?", cutoff);
    }

    /** Called after a business transaction commits: publish now instead of at the next poll. */
    public void nudge() {
        if (wakeUp.availablePermits() == 0) {
            wakeUp.release();
        }
    }

    private void loop() {
        long backoffMs = 0;
        while (running) {
            try {
                if (backoffMs > 0) {
                    Thread.sleep(backoffMs);
                }
                int sent = relayOnce();
                backoffMs = 0;
                if (sent >= config.getBatchSize()) {
                    continue; // more waiting: drain without sleeping
                }
                maybeCleanup();
                wakeUp.tryAcquire(config.getPollInterval().toMillis(), TimeUnit.MILLISECONDS);
                wakeUp.drainPermits();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                backoffMs = Math.min(backoffMs == 0 ? 500 : backoffMs * 2, 10_000);
                log.warn("Outbox relay iteration failed (retry in {} ms): {}", backoffMs, rootMessage(e));
            }
        }
    }

    private void maybeCleanup() {
        long now = clock.millis();
        if (now - lastCleanup >= config.getCleanupInterval().toMillis()) {
            lastCleanup = now;
            int deleted = cleanup();
            if (deleted > 0) {
                log.info("Outbox cleanup removed {} sent events", deleted);
            }
        }
    }

    @Override
    public void start() {
        if (!config.isEnabled() || running) {
            return;
        }
        running = true;
        lastCleanup = clock.millis();
        worker = new Thread(this::loop, "outbox-relay");
        worker.setDaemon(true);
        worker.start();
        log.info("Outbox relay started (poll {} ms, batch {})", config.getPollInterval().toMillis(), config.getBatchSize());
    }

    @Override
    public void stop() {
        running = false;
        if (worker != null) {
            worker.interrupt();
            try {
                worker.join(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /** Start after Kafka/JDBC beans, stop before them. */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 100;
    }

    private static Map<String, String> readHeaders(String json) {
        try {
            return json == null || json.isBlank() ? Map.of() : EventJson.mapper().readValue(json, HEADERS);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    static String rootMessage(Throwable t) {
        Throwable root = t;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root.getClass().getSimpleName() + ": " + root.getMessage();
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    record Row(long id, String eventId, String aggregateId, String eventType, int schemaVersion, String topic,
               String envelope, String headers) {
    }
}
