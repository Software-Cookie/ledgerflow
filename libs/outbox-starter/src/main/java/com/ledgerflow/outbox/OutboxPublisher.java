package com.ledgerflow.outbox;

import java.util.UUID;

/**
 * Records an event to be published. Must be called inside the business transaction: the event row commits or
 * rolls back together with the business change. Calling it without a transaction is a bug and fails fast.
 */
public interface OutboxPublisher {

    /**
     * @param aggregateType    e.g. "Order"
     * @param aggregateId      partition key; all events of one aggregate are delivered in order
     * @param aggregateVersion version of the aggregate after this change (for consumers' stale-event checks)
     * @param payload          a record registered in {@link com.ledgerflow.events.EventCatalog}
     * @param correlationId    the saga / flow id
     * @param causationId      id of the event that caused this one, or null
     * @return the new event id
     */
    UUID publish(String aggregateType, String aggregateId, long aggregateVersion, Object payload,
                 String correlationId, String causationId);
}
