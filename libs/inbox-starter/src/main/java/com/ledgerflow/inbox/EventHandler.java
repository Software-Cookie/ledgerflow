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

    /**
     * {@code true} (default): the dispatcher opens one transaction around inbox insert + {@link #handle}.
     * {@code false}: the handler manages its own transactions, e.g. to call an external system (a payment
     * provider) <em>between</em> two short transactions instead of holding a DB transaction open during a slow
     * remote call. Such a handler must record the inbox row itself ({@link Inbox#markProcessed}) in its final
     * transaction and must be safe to re-run from the start.
     */
    default boolean transactional() {
        return true;
    }
}
