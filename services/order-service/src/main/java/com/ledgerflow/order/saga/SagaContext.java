package com.ledgerflow.order.saga;

import java.time.Instant;
import java.util.UUID;

/** What a step's lambdas get to see: the saga, the aggregate it drives, the time, and why it is compensating. */
public record SagaContext(SagaInstance saga, Instant now) {

    public UUID sagaId() {
        return saga.getId();
    }

    public String aggregateId() {
        return saga.getAggregateId();
    }

    public UUID aggregateUuid() {
        return UUID.fromString(saga.getAggregateId());
    }

    public String failureReason() {
        return saga.getFailureReason() == null ? "compensation" : saga.getFailureReason();
    }
}
