package com.ledgerflow.inbox;

import com.ledgerflow.events.EventEnvelope;

import java.util.Set;

/**
 * A bean that handles some event types. {@link #handle} runs inside a database transaction together with the
 * inbox insert; throw to roll back and retry. Unknown event types are ignored (forward compatibility).
 */
public interface EventHandler {

    Set<String> eventTypes();

    void handle(EventEnvelope event);

    /**
     * {@code true} (default): deduplicate by event id with the processed_event table.
     * {@code false}: the handler is idempotent by construction (e.g. a version-guarded upsert).
     */
    default boolean useInbox() {
        return true;
    }
}
