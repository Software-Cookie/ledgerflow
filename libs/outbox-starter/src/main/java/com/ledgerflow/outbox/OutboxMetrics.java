package com.ledgerflow.outbox;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Duration;

/**
 * Outbox lag gauges. "Lag" = age of the oldest unsent event: if the relay or Kafka is down it grows, and an
 * alert fires long before customers notice. Values are cached briefly so a Prometheus scrape never hammers the DB.
 */
public class OutboxMetrics {

    private static final long CACHE_MS = Duration.ofSeconds(5).toMillis();

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private volatile long cachedAt;
    private volatile long pending;
    private volatile long lagSeconds;

    public OutboxMetrics(JdbcTemplate jdbc, MeterRegistry meters, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
        Gauge.builder("ledgerflow.outbox.pending", this, m -> m.refresh().pending)
                .description("Unsent outbox events").register(meters);
        Gauge.builder("ledgerflow.outbox.lag.seconds", this, m -> m.refresh().lagSeconds)
                .description("Age of the oldest unsent outbox event").baseUnit("seconds").register(meters);
    }

    synchronized OutboxMetrics refresh() {
        long now = clock.millis();
        if (now - cachedAt < CACHE_MS) {
            return this;
        }
        try {
            jdbc.query("""
                    SELECT count(*) AS pending,
                           COALESCE(EXTRACT(EPOCH FROM (now() - min(created_at))), 0)::bigint AS lag
                    FROM outbox_event WHERE sent_at IS NULL""", rs -> {
                pending = rs.getLong("pending");
                lagSeconds = rs.getLong("lag");
            });
        } catch (RuntimeException e) {
            // keep the last known values; the DB being down is visible through other metrics
        }
        cachedAt = now;
        return this;
    }
}
