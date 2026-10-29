package com.ledgerflow.inbox;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

/** The processed_event table. */
public class Inbox {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public Inbox(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * Marks the event as processed by this consumer. Must run in the transaction of the side effect.
     *
     * @return {@code true} if this is the first time, {@code false} if it is a duplicate (skip the side effect)
     */
    public boolean markProcessed(String consumer, UUID eventId, String eventType) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Inbox.markProcessed must run inside the side effect's transaction");
        }
        int inserted = jdbc.update("""
                        INSERT INTO processed_event (consumer, event_id, event_type, processed_at) VALUES (?, ?, ?, ?)
                        ON CONFLICT (consumer, event_id) DO NOTHING""",
                consumer, eventId, eventType, Timestamp.from(clock.instant()));
        return inserted == 1;
    }

    public boolean wasProcessed(String consumer, UUID eventId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM processed_event WHERE consumer = ? AND event_id = ?",
                Integer.class, consumer, eventId);
        return n != null && n > 0;
    }

    public int cleanup(java.time.Duration retention) {
        return jdbc.update("DELETE FROM processed_event WHERE processed_at < ?",
                Timestamp.from(clock.instant().minus(retention)));
    }
}
